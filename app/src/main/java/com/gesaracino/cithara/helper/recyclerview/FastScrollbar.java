package com.gesaracino.cithara.helper.recyclerview;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.IdRes;
import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/**
 * The fast scroller of a long list: a handle and, while it is dragged, a bubble with the letter of
 * the group under it.
 * <p>
 * The handle is not always there. It appears while the list scrolls and fades out
 * {@link #HANDLE_HIDE_DELAY} ms after the list is idle (not while it is dragged), and it never
 * appears on a list that fits the screen. While it is hidden, and wherever it is not, a touch in
 * this view is not taken: {@link #onTouchEvent} returns false for the down event, so it falls
 * through to the list below.
 */
public class FastScrollbar extends LinearLayout {
    private static final int BUBBLE_ANIMATION_DURATION = 100;
    private static final int TRACK_SNAP_RANGE = 5;

    /** Idle time before the handle fades out. */
    static final long HANDLE_HIDE_DELAY = 1500;
    private static final int HANDLE_FADE_IN_DURATION = 150;
    private static final int HANDLE_FADE_OUT_DURATION = 300;
    /** How far above and below the handle a touch still grabs it. */
    private static final int HANDLE_VERTICAL_SLOP_DP = 12;

    private TextView bubble;
    private View handle;
    private RecyclerView recyclerView;
    private int height;
    private boolean isInitialized = false;
    private ObjectAnimator currentAnimator = null;

    // State is kept in these two flags, never read back from an animation, so it is the same with
    // the animations turned off (animator duration scale 0).
    private boolean handleShown = false;
    private boolean dragging = false;
    private ObjectAnimator handleAnimator = null;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideRunnable = this::hideHandle;

    private final RecyclerView.OnScrollListener onScrollListener = new RecyclerView.OnScrollListener() {
        @Override
        public void onScrolled(@NonNull final RecyclerView recyclerView, final int dx, final int dy) {
            updateBubbleAndHandlePosition();
            if (dx == 0 && dy == 0) return;
            revealHandle();
            if (recyclerView.getScrollState() == RecyclerView.SCROLL_STATE_IDLE) scheduleHide();
        }

        @Override
        public void onScrollStateChanged(@NonNull final RecyclerView recyclerView, final int newState) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) scheduleHide();
            else revealHandle();
        }
    };

    // The data or the size of the list changed: a handle that is up for a list that no longer
    // scrolls goes away at once.
    private final View.OnLayoutChangeListener onLayoutChangeListener =
            (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                if (handleShown && !dragging && !canScroll()) hideHandleNow();
            };

    public interface BubbleTextGetter {
        String getTextToShowInBubble(int pos);
    }

    public FastScrollbar(final Context context, final AttributeSet attrs, final int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    public FastScrollbar(final Context context) {
        super(context);
        init(context);
    }

    public FastScrollbar(final Context context, final AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    protected void init(Context context) {
        if (isInitialized) return;
        isInitialized = true;
        setOrientation(HORIZONTAL);
        setClipChildren(false);
    }

    public void setViewsToUse(@LayoutRes int layoutResId, @IdRes int bubbleResId, @IdRes int handleResId) {
        final LayoutInflater inflater = LayoutInflater.from(getContext());
        inflater.inflate(layoutResId, this, true);
        bubble = findViewById(bubbleResId);
        if (bubble != null) bubble.setVisibility(INVISIBLE);
        handle = findViewById(handleResId);
        if (handle != null) handle.setAlpha(0f);
    }

    /** True while the handle is up (or fading in): the only time a touch on it is taken. */
    public boolean isHandleShown() {
        return handleShown;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        height = h;
        updateBubbleAndHandlePosition();
    }

    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // Not taken unless it is on the handle, and the handle is up: the strip over the
                // list is full of the list's own buttons.
                if (!isOnHandle(event)) return false;
                dragging = true;
                handler.removeCallbacks(hideRunnable);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (currentAnimator != null) currentAnimator.cancel();
                if (bubble != null && bubble.getVisibility() == INVISIBLE) showBubble();
                handle.setSelected(true);
                dragTo(event.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging) return false;
                dragTo(event.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) return false;
                dragging = false;
                handle.setSelected(false);
                hideBubble();
                scheduleHide();
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void dragTo(float y) {
        setBubbleAndHandlePosition(y);
        setRecyclerViewPosition(y);
    }

    private boolean isOnHandle(@NonNull MotionEvent event) {
        if (!handleShown || handle == null) return false;
        final float slop = HANDLE_VERTICAL_SLOP_DP * getResources().getDisplayMetrics().density;
        final float x = event.getX();
        final float y = event.getY();
        return x >= handle.getX() && x <= handle.getX() + handle.getWidth()
                && y >= handle.getY() - slop && y <= handle.getY() + handle.getHeight() + slop;
    }

    private boolean canScroll() {
        return recyclerView != null && (recyclerView.canScrollVertically(-1) || recyclerView.canScrollVertically(1));
    }

    /** The list is moving: show the handle, unless there is nothing to scroll, and keep it up. */
    private void revealHandle() {
        handler.removeCallbacks(hideRunnable);
        if (handle == null || !canScroll()) return;
        handleShown = true;
        animateHandleTo(1f, HANDLE_FADE_IN_DURATION);
    }

    /** The list is idle: fade the handle out after {@link #HANDLE_HIDE_DELAY}, unless it is held. */
    private void scheduleHide() {
        handler.removeCallbacks(hideRunnable);
        if (handleShown && !dragging) handler.postDelayed(hideRunnable, HANDLE_HIDE_DELAY);
    }

    private void hideHandle() {
        if (dragging) return;
        handleShown = false;
        animateHandleTo(0f, HANDLE_FADE_OUT_DURATION);
    }

    private void hideHandleNow() {
        handler.removeCallbacks(hideRunnable);
        handleShown = false;
        if (handleAnimator != null) handleAnimator.cancel();
        handleAnimator = null;
        if (handle != null) handle.setAlpha(0f);
    }

    private void animateHandleTo(float alpha, int duration) {
        if (handle == null) return;
        if (handleAnimator != null) handleAnimator.cancel();
        if (handle.getAlpha() == alpha) {
            handleAnimator = null;
            return;
        }
        handleAnimator = ObjectAnimator.ofFloat(handle, View.ALPHA, alpha).setDuration(duration);
        handleAnimator.start();
    }

    public void setRecyclerView(final RecyclerView recyclerView) {
        if (this.recyclerView != recyclerView) {
            if (this.recyclerView != null) {
                this.recyclerView.removeOnScrollListener(onScrollListener);
                this.recyclerView.removeOnLayoutChangeListener(onLayoutChangeListener);
            }
            this.recyclerView = recyclerView;
            if (this.recyclerView == null) return;
            recyclerView.addOnScrollListener(onScrollListener);
            recyclerView.addOnLayoutChangeListener(onLayoutChangeListener);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        handler.removeCallbacks(hideRunnable);
        if (handleAnimator != null) handleAnimator.cancel();
        handleAnimator = null;
        dragging = false;
        if (recyclerView != null) {
            recyclerView.removeOnScrollListener(onScrollListener);
            recyclerView.removeOnLayoutChangeListener(onLayoutChangeListener);
            recyclerView = null;
        }
    }

    private void setRecyclerViewPosition(float y) {
        if (recyclerView != null) {
            final int itemCount = recyclerView.getAdapter().getItemCount();
            float proportion;
            if (handle.getY() == 0) proportion = 0f;
            else if (handle.getY() + handle.getHeight() >= height - TRACK_SNAP_RANGE)
                proportion = 1f;
            else proportion = y / (float) height;
            final int targetPos = getValueInRange(0, itemCount - 1, (int) (proportion * (float) itemCount));
            ((LinearLayoutManager) recyclerView.getLayoutManager()).scrollToPositionWithOffset(targetPos, 0);
            final String bubbleText = getBubbleText(recyclerView.getAdapter(), targetPos);
            if (bubble != null) {
                bubble.setText(bubbleText);
                if (TextUtils.isEmpty(bubbleText)) {
                    hideBubble();
                } else if (bubble.getVisibility() == View.INVISIBLE) {
                    showBubble();
                }
            }
        }
    }

    /**
     * The text of the bubble at this position: the adapter's own when it gives one; for a
     * ConcatAdapter, that of the adapter the position falls in, at its own position. Null (no
     * bubble) where that adapter gives none, as for a row that is not part of an alphabetical group.
     */
    private static String getBubbleText(RecyclerView.Adapter<?> adapter, int position) {
        if (adapter instanceof ConcatAdapter) {
            if (position < 0 || position >= adapter.getItemCount()) return null;
            final Pair<RecyclerView.Adapter<? extends RecyclerView.ViewHolder>, Integer> wrapped =
                    ((ConcatAdapter) adapter).getWrappedAdapterAndPosition(position);
            return wrapped.first instanceof BubbleTextGetter
                    ? ((BubbleTextGetter) wrapped.first).getTextToShowInBubble(wrapped.second)
                    : null;
        }
        return adapter instanceof BubbleTextGetter
                ? ((BubbleTextGetter) adapter).getTextToShowInBubble(position)
                : null;
    }

    private int getValueInRange(int min, int max, int value) {
        int minimum = Math.max(min, value);
        return Math.min(minimum, max);
    }

    private void updateBubbleAndHandlePosition() {
        if (handle == null || recyclerView == null || handle.isSelected()) return;

        final int verticalScrollOffset = recyclerView.computeVerticalScrollOffset();
        final int verticalScrollRange = recyclerView.computeVerticalScrollRange();
        final float scrollable = (float) verticalScrollRange - height;
        final float proportion = scrollable > 0 ? (float) verticalScrollOffset / scrollable : 0f;
        setBubbleAndHandlePosition(height * proportion);
    }

    private void setBubbleAndHandlePosition(float y) {
        final int handleHeight = handle.getHeight();
        handle.setY(getValueInRange(0, height - handleHeight, (int) (y - handleHeight / 2)));
        if (bubble != null) {
            int bubbleHeight = bubble.getHeight();
            bubble.setY(getValueInRange(0, height - bubbleHeight - handleHeight / 2, (int) (y - bubbleHeight)));
        }
    }

    private void showBubble() {
        if (bubble == null) return;
        bubble.setVisibility(VISIBLE);
        if (currentAnimator != null) currentAnimator.cancel();
        currentAnimator = ObjectAnimator.ofFloat(bubble, "alpha", 0f, 1f).setDuration(BUBBLE_ANIMATION_DURATION);
        currentAnimator.start();
    }

    private void hideBubble() {
        if (bubble == null) return;
        if (currentAnimator != null) currentAnimator.cancel();
        currentAnimator = ObjectAnimator.ofFloat(bubble, "alpha", 1f, 0f).setDuration(BUBBLE_ANIMATION_DURATION);
        currentAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                super.onAnimationEnd(animation);
                bubble.setVisibility(INVISIBLE);
                currentAnimator = null;
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                super.onAnimationCancel(animation);
                bubble.setVisibility(INVISIBLE);
                currentAnimator = null;
            }
        });
        currentAnimator.start();
    }
    /** True while the user holds the handle: a pull to refresh must not take that drag. */
    public boolean isDragging() {
        return handle != null && handle.isSelected();
    }
}
