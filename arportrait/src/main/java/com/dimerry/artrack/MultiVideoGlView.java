package com.dimerry.artrack;

import android.content.Context;
import android.widget.FrameLayout;

/**
 * 多路叠加视频容器：6 个物理视图，但最多同时占用 5 路。
 *
 * <p>Compose 只挂一个 AndroidView，ScanModeController 通过 {@link #view(int)}
 * 取子视图。第 6 个视图始终留作“干净换乘位”：退出播放的目标其视图会被
 * 摘除并由 {@link #attachFreshView(int)} 重建，新目标永远不接过旧目标的
 * TextureView / SurfaceTexture / 解码队列。</p>
 */
public class MultiVideoGlView extends FrameLayout {

    /** 物理视图数：5 路播放 + 1 路干净换乘位。 */
    public static final int MAX_TARGETS = 6;
    /** 同时占用视图的目标上限。 */
    public static final int MAX_LIVE = 5;
    private final VideoGlView[] views = new VideoGlView[MAX_TARGETS];

    public MultiVideoGlView(Context context) {
        super(context);
        setClipChildren(false);
        setClipToPadding(false);
        for (int i = 0; i < MAX_TARGETS; i++) {
            VideoGlView v = new VideoGlView(context);
            v.setDirectMode(false);
            views[i] = v;
            addView(v, new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
    }

    public VideoGlView view(int index) {
        return index >= 0 && index < views.length ? views[index] : null;
    }

    /**
     * 摘下并移除一个索引上的视图，返回旧视图交给调用方异步 shutdown。
     * 摘除后该索引在重建前不可再分配。
     */
    public VideoGlView detachView(int index) {
        if (index < 0 || index >= views.length) return null;
        VideoGlView old = views[index];
        if (old == null) return null;
        views[index] = null;
        removeView(old);
        return old;
    }

    /**
     * 在一个空索引上创建全新的 VideoGlView，保证没有旧 SurfaceTexture、
     * 旧解码队列和旧播放代数。该索引在调用方清空并重建完成后才可重新分配。
     */
    public VideoGlView attachFreshView(int index) {
        if (index < 0 || index >= views.length) return null;
        if (views[index] != null) return views[index];
        VideoGlView v = new VideoGlView(getContext());
        v.setDirectMode(false);
        views[index] = v;
        v.setViewSize(Math.max(1, getWidth()), Math.max(1, getHeight()));
        addView(v, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        v.post(() -> v.setViewSize(
                Math.max(1, getWidth()), Math.max(1, getHeight())));
        return v;
    }
}
