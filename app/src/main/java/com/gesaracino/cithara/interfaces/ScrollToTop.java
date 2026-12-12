package com.gesaracino.cithara.interfaces;

/**
 * A screen that can bring its content back to the top. The root screens of the bottom bar tabs
 * implement it: reselecting the tab they belong to calls it when the tab is already on that screen.
 */
public interface ScrollToTop {
    void scrollToTop();
}
