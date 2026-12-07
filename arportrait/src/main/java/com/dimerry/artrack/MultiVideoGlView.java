package com.dimerry.artrack;

import android.content.Context;
import android.widget.FrameLayout;

/**
 * 最多 6 个叠加视频的容器；每个目标占一个 VideoGlView。
 *
 * <p>Compose 只需要挂一个 AndroidView，ScanModeController 通过 {@link #view(int)}
 * 取子视图，每个子视图有独立 GL 线程、SurfaceTexture 和 VideoOverlay。</p>
 */
public class MultiVideoGlView extends FrameLayout {

    public static final int MAX_TARGETS = 6;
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
}
