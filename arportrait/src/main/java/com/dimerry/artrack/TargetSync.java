package com.dimerry.artrack;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 云端素材库 -> 本地目标库 的同步器。
 *
 * 云端 /api/v1/items 的每条记录（照片 + 可选视频）都是可识别的目标，
 * 这里把还没入库的记录原图下载下来、解码成目标图写进 TargetStore，
 * 并把 remoteId 记下来，后续识别命中即可直接关联到云端记录与其叠加视频。
 *
 * 全程跑在后台线程，不碰 UI；调用方负责线程与提示。
 */
public final class TargetSync {

    private static final String TAG = "TargetSync";
    /** 目标图与相册缓存已从 cache 迁到 files，避免系统清缓存后每次同步都重下 */
    private static final java.util.Set<String> MIGRATED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static class Result {
        public int total;
        public int added;
        public int skipped;
        public int failed;
        /** 本次额外登记到目标上的本地视频数 */
        public int videos;
        /** 本次下载的服务端预编译 marker 数 */
        public int markers;
        /** 所有记录都已在本地，且没有需要补下载的文件 */
        public boolean upToDate;
        /** 已有一个同步在跑，本次直接跳过（不重复下载、不并发入库） */
        public boolean busy;
        /** 扫描模式退出/重建时取消，本次只处理了一部分记录 */
        public boolean cancelled;
        /** 失败项明细（照片名 + 原因），同步结果里要能说清楚是哪几张 */
        public final java.util.List<String> failedNames = new java.util.ArrayList<>();

        void fail(String name, String why) {
            failed++;
            String n = name == null || name.isEmpty() ? "未命名" : name;
            if (failedNames.size() < 8) failedNames.add(n + "：" + why);
        }

        public String summary() {
            if (busy) return "目标库同步正在进行中";
            StringBuilder sb = new StringBuilder();
            if (upToDate) {
                sb.append("目标库已是最新（").append(skipped).append(" 个）");
                if (videos > 0) sb.append("，补挂视频 ").append(videos);
                return sb.toString();
            }
            sb.append("目标库 +").append(added);
            if (videos > 0) sb.append("，视频 ").append(videos);
            if (skipped > 0) sb.append("，已存在 ").append(skipped);
            if (failed > 0) {
                sb.append("，失败 ").append(failed);
                if (!failedNames.isEmpty()) {
                    sb.append("：");
                    for (int i = 0; i < failedNames.size() && i < 3; i++) {
                        if (i > 0) sb.append("；");
                        sb.append(failedNames.get(i));
                    }
                    if (failedNames.size() > 3) sb.append(" 等");
                }
            }
            return sb.toString();
        }
    }

    public interface Progress {
        /** @param done 已处理条数；total 为总条数 */
        void onStep(int done, int total);
    }

    /** 同步取消信号：扫描模式退出或重建时，让跑到一半的全库同步在条目间尽快收尾 */
    public interface Cancel {
        boolean cancelled();
    }

    private static boolean cancelled(Cancel cancel) {
        return cancel != null && cancel.cancelled();
    }

    /** 全库同步的单航班闸门：同一时刻只允许一个 sync 在跑 */
    private static final AtomicBoolean SYNCING = new AtomicBoolean();

    private TargetSync() {
    }

    /**
     * 拉取云端列表并把缺失的记录补进本地目标库。
     * 网络异常不抛出，计入 failed；返回的 Result 供调用方展示。
     */
    public static Result sync(Context ctx, Backend backend, TargetStore store, Progress cb) {
        return sync(ctx, backend, store, null, cb);
    }

    /**
     * @param videoDir 已下载好的叠加视频目录（云端相册同步用的相册缓存目录），
     *                 传 null 表示不带视频；命中该目录下的 v_&lt;id&gt;.mp4 就登记到目标上，
     *                 这样识别命中后直接播本地文件，不必再走边下边播。
     */
    public static Result sync(Context ctx, Backend backend, TargetStore store,
                              File videoDir, Progress cb) {
        return sync(ctx, backend, store, videoDir, cb, null);
    }

    /**
     * @param cancel 可选取消信号；每处理一条记录前检查一次，退出扫描模式时用
     */
    public static Result sync(Context ctx, Backend backend, TargetStore store,
                              File videoDir, Progress cb, Cancel cancel) {
        // 单航班：扫描模式进入时的自动同步和设置页/相册的手动同步可能同时触发。
        // 两个同步并行会重复下载，还会把同一张新照片二次入库（目标库 100 变 101）。
        if (!SYNCING.compareAndSet(false, true)) {
            Result busy = new Result();
            busy.busy = true;
            return busy;
        }
        try {
            return syncLocked(ctx, backend, store, videoDir, cb, cancel);
        } finally {
            SYNCING.set(false);
        }
    }

    private static Result syncLocked(Context ctx, Backend backend, TargetStore store,
                                     File videoDir, Progress cb, Cancel cancel) {
        Result r = new Result();
        if (cancelled(cancel)) {
            r.cancelled = true;
            return r;
        }
        List<Backend.RemoteItem> items;
        boolean completeList;
        try {
            Backend.ItemList listing = backend.itemsDetailed(false, "");
            items = listing.items;
            // 达到翻页上限时列表不完整：绝不能据此删本地目标。
            completeList = !listing.truncated;
            if (listing.truncated) {
                Log.w(TAG, "cloud list truncated at page cap; skip pruning local targets");
            }
        } catch (Throwable t) {
            Log.w(TAG, "list failed", t);
            r.failed = 1;
            return r;
        }
        if (items == null) return r;

        // 云端列表现在是「当前账号自己的作品」；把已经从列表消失的远端目标
        // （例如管理员以前误同步的成员照片）从本地目标库删掉，避免继续被识别。
        if (completeList) {
            Set<String> remoteIds = new HashSet<>();
            for (Backend.RemoteItem it : items) if (it != null) remoteIds.add(it.id);
            for (int i = store.size() - 1; i >= 0; i--) {
                if (cancelled(cancel)) {
                    r.cancelled = true;
                    return r;
                }
                String rid = store.remoteId(i);
                if (rid != null && !remoteIds.contains(rid)) store.remove(i);
            }
        }
        if (items.isEmpty()) return r;

        r.total = items.size();

        // 快速通道：所有记录都已有本地目标，只补挂相册缓存里的视频，不再碰网络下载
        boolean allPresent = true;
        for (Backend.RemoteItem it : items) {
            if (it == null || store.indexOfRemote(it.id) < 0) {
                allPresent = false;
                break;
            }
        }
        if (allPresent) {
            for (Backend.RemoteItem it : items) {
                if (cancelled(cancel)) {
                    r.cancelled = true;
                    break;
                }
                if (it == null) continue;
                int exist = store.indexOfRemote(it.id);
                if (exist >= 0 && videoDir != null && it.hasVideo()) {
                    // 不管 store 里有没有旧路径都指到当前相册缓存：云端换过视频后
                    // 旧 videos/<id>.mp4 不能再被优先播放。
                    String vp = videoOf(videoDir, it.id, it.videoName);
                    if (vp != null) {
                        store.setVideo(exist, vp);
                        r.videos++;
                    }
                }
                if (it.hasVideo() && ensureMarker(backend, store, exist, it.id)) r.markers++;
                r.skipped++;
            }
            r.upToDate = true;
            store.flushWrites();
            if (cb != null) cb.onStep(r.total, r.total);
            return r;
        }

        File dir = cloudDir(ctx);
        for (int i = 0; i < items.size(); i++) {
            if (cancelled(cancel)) {
                r.cancelled = true;
                break;
            }
            Backend.RemoteItem it = items.get(i);
            if (cb != null) cb.onStep(i, r.total);
            if (it == null) {
                r.fail(null, "记录为空");
                continue;
            }
            int exist = store.indexOfRemote(it.id);
            if (exist >= 0) {
                // 已在库里但还没挂视频：把云端相册同步下来的视频补登记上
                if (videoDir != null && it.hasVideo()) {
                    String vp = videoOf(videoDir, it.id, it.videoName);
                    if (vp != null) {
                        store.setVideo(exist, vp);
                        r.videos++;
                    }
                }
                if (it.hasVideo() && ensureMarker(backend, store, exist, it.id)) r.markers++;
                r.skipped++;
                continue;
            }
            if (it.imageName == null || it.imageName.isEmpty()) {
                r.fail(it.displayName(), "缺少图片文件名");
                continue;
            }

            File f = new File(dir, it.id + ".jpg");
            Bitmap bmp = decode(f, 1024);
            if (bmp == null && f.exists()) {
                // 上次下到一半/缓存损坏：删掉重下一次，避免永久失败
                f.delete();
            }
            if (bmp == null) {
                long got = -1;
                try {
                    // 同步照片走单流 downloadFresh：大图走多段 Range 时，某些代理/网络会在
                    // 分段连接上返回半截或 400，表现为同一张图反复「下载失败」。
                    got = backend.downloadFresh("/f/" + it.imageName, f);
                } catch (Throwable t) {
                    Log.w(TAG, "download failed " + it.id, t);
                }
                if (got <= 0) {
                    String why = backend.lastDownloadError == null
                            || backend.lastDownloadError.isEmpty()
                            ? "下载失败" : "下载失败：" + backend.lastDownloadError;
                    r.fail(it.displayName(), why);
                    continue;
                }
                bmp = decode(f, 1024);
                if (bmp == null) {
                    r.fail(it.displayName(), "解码失败（" + (f.length() / 1024) + " KB）");
                    continue;
                }
            }
            String vp = videoDir != null && it.hasVideo() ? videoOf(videoDir, it.id, it.videoName) : null;
            int idx = store.add(bmp, nameOf(it, store.size() + 1), it.id, vp);
            bmp.recycle();
            if (idx < 0) {
                r.fail(it.displayName(), "入库失败（特征不足或写盘失败）");
            } else {
                r.added++;
                if (vp != null) r.videos++;
                if (it.hasVideo() && ensureMarker(backend, store, idx, it.id)) r.markers++;
            }
        }
        store.flushWrites();
        if (cb != null) cb.onStep(r.total, r.total);
        return r;
    }

    /**
     * 下载服务端预编译的 .tracear 到本地缓存；失败不影响目标同步，扫描时会回退本机编译。
     * 服务端 marker 端点只对带视频的可见作品开放。
     */
    private static boolean ensureMarker(Backend backend, TargetStore store, int idx, String itemId) {
        if (idx < 0 || itemId == null || itemId.isEmpty()) return false;
        try {
            File src = store.fileFor(idx);
            if (src == null) return false;
            File cache = store.tracearCacheFile(src.getName(), TracearScanner.MARKER_MAX_SIDE);
            if (cache.exists() && cache.length() > 16) return false;
            File dir = cache.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            long got = backend.downloadFresh(
                "/api/v1/scan/marker/" + itemId + "?size=" + TracearScanner.MARKER_MAX_SIDE,
                cache);
            if (got > 16) return true;
            if (cache.exists()) cache.delete();
        } catch (Throwable t) {
            Log.w(TAG, "marker download failed " + itemId, t);
        }
        return false;
    }

    /**
     * 上传成功后直接把这份本地文件入目标库，不再等「同步」把服务端文件下载回来。
     *
     * 主图优先用本地预处理后的 JPEG/原图；本地解不了（例如老机型不支持 HEIC）才回退下载
     * 服务端已转好的 JPEG。视频只在本地可读时挂上，服务端转码版仍由命中后懒加载兜底。
     */
    public static int addUploaded(Context ctx, Backend backend, TargetStore store,
                                  File image, File video, Backend.Upload up) {
        if (up == null || !up.ok || up.id == null || up.id.isEmpty() || store == null) return -1;

        String vp = persistVideo(ctx, up.id, video);
        int exist = store.indexOfRemote(up.id);
        if (exist >= 0) {
            // 上传成功后把视频钉到持久目录，避免目标被删时连带删掉拍摄队列还要用的原片
            if (vp != null) store.setVideo(exist, vp);
            cacheForAlbum(ctx, up.id, image, vp);
            store.flushWrites();
            return exist;
        }

        Bitmap bmp = decode(image, 1024);
        if (bmp == null && backend != null && up.imageName != null && !up.imageName.isEmpty()) {
            File f = new File(cloudDir(ctx), up.id + ".jpg");
            try {
                boolean got = (f.exists() && f.length() > 0)
                        || backend.download("/f/" + up.imageName, f) > 0;
                bmp = got ? decode(f, 1024) : null;
            } catch (Throwable t) {
                Log.w(TAG, "fallback image download failed " + up.id, t);
            }
        }
        if (bmp == null) return -1;

        String name = "上传 " + new SimpleDateFormat("MM-dd HH:mm", Locale.US)
                .format(new Date());
        int idx = store.add(bmp, name, up.id, vp);
        bmp.recycle();
        if (idx >= 0) cacheForAlbum(ctx, up.id, image, vp);
        store.flushWrites();
        return idx;
    }

    /** 云端目标图缓存目录（持久目录，不用 cache） */
    public static File cloudDir(Context ctx) {
        return ensureDir(ctx, "cloud");
    }

    /** 云端相册缓存目录（持久目录，不用 cache） */
    public static File albumDir(Context ctx) {
        return ensureDir(ctx, "album");
    }

    private static File ensureDir(Context ctx, String name) {
        File d = new File(ctx.getFilesDir(), name);
        if (!d.exists()) d.mkdirs();
        String key = d.getAbsolutePath();
        if (!MIGRATED.contains(key)) {
            synchronized (MIGRATED) {
                if (!MIGRATED.contains(key)) {
                    migrateCacheDir(new File(ctx.getCacheDir(), name), d);
                    MIGRATED.add(key);
                }
            }
        }
        return d;
    }

    /** 老版本把下载物放在 cache，升级后第一次访问时搬到 files，避免重复下载 */
    private static void migrateCacheDir(File oldDir, File newDir) {
        if (oldDir == null || !oldDir.isDirectory()) return;
        File[] files = oldDir.listFiles();
        if (files == null) return;
        for (File src : files) {
            if (src == null || !src.isFile()) continue;
            File dst = new File(newDir, src.getName());
            if (dst.exists() && dst.length() == src.length()) {
                src.delete();
                continue;
            }
            if (src.renameTo(dst)) continue;
            try {
                copyFile(src, dst);
                src.delete();
            } catch (Throwable t) {
                Log.w(TAG, "migrate failed " + src.getName(), t);
            }
        }
    }

    /** 把上传用的本地视频复制到目标库的持久目录，上传缓存删掉也不会丢 */
    private static String persistVideo(Context ctx, String remoteId, File video) {
        if (video == null || !video.isFile() || video.length() == 0) return null;
        File dir = TargetStore.get(ctx).videosDir();
        String name = video.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot).toLowerCase(Locale.US) : ".mp4";
        if (!ext.matches("\\.[a-z0-9]{1,5}")) ext = ".mp4";
        File dst = new File(dir, "u_" + remoteId + ext);
        if (video.getAbsolutePath().equals(dst.getAbsolutePath())
                || (dst.exists() && dst.length() == video.length())) {
            return dst.getAbsolutePath();
        }
        try {
            copyFile(video, dst);
            return dst.getAbsolutePath();
        } catch (Throwable t) {
            Log.w(TAG, "persist video failed " + remoteId, t);
            return null;
        }
    }

    /**
     * 把自己刚上传的图/视频放进云端相册缓存。这样点「同步」时本地已有文件，
     * 不会为了同一张照片再跑一遍下载；服务端转码视频尚未产出时仍由同步补。
     */
    private static void cacheForAlbum(Context ctx, String remoteId, File image, String videoPath) {
        if (remoteId == null || remoteId.isEmpty()) return;
        File dir = albumDir(ctx);
        try {
            if (image != null && image.isFile() && image.length() > 0 && UploadKit.isJpeg(image)) {
                File dst = new File(dir, "b_" + remoteId + ".jpg");
                if (!dst.exists() || dst.length() == 0) copyFile(image, dst);
            }
        } catch (Throwable t) {
            Log.w(TAG, "album image cache failed " + remoteId, t);
        }
        // 视频不再缓存本地原片：云端相册必须用服务端转码后的版本（已按照片比例/方向处理），
        // 本地原片只留在目标库的 u_<id> 里给 AR 叠加用。否则会出现比例不对、位置偏移。
    }

    private static void copyFile(File src, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
    }

    /** 云端相册同步下来的叠加视频（v_<id>.<ext>），存在才返回路径 */
    private static String videoOf(File dir, String id, String expectedName) {
        if (dir == null || id == null || id.isEmpty()) return null;
        // 相册缓存可能用不同扩展名；有 .server 标记时还要确认它仍对应当前视频，
        // 否则云端换过视频后会一直播旧文件。
        File mark = new File(dir, "v_" + id + ".server");
        if (mark.exists()) {
            try {
                String marked = new String(java.nio.file.Files.readAllBytes(mark.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                if (expectedName != null && !expectedName.isEmpty() && !marked.equals(expectedName)) {
                    return null;
                }
            } catch (Throwable ignore) {
            }
        }
        File best = null;
        File[] files = dir.listFiles((d, n) -> n.startsWith("v_" + id + ".") && !n.endsWith(".server"));
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.length() > 0 && (best == null || f.length() > best.length())) {
                    best = f;
                }
            }
        }
        return best == null ? null : best.getAbsolutePath();
    }

    /** 用云端创建时间做目标名，解析失败时退回序号命名 */
    private static String nameOf(Backend.RemoteItem it, int seq) {
        String t = it.createdAt == null ? "" : it.createdAt;
        if (t.length() >= 19) {
            try {
                SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
                in.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date d = in.parse(t.substring(0, 19));
                if (d != null) {
                    SimpleDateFormat out = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
                    return out.format(d);
                }
            } catch (Throwable ignore) {
            }
        }
        return "云端 " + seq;
    }

    /** 按长边上限采样解码，避免大图占满内存 */
    private static Bitmap decode(File f, int maxSide) {
        return ImageKit.decodeSampledOriented(f, maxSide);
    }
}
