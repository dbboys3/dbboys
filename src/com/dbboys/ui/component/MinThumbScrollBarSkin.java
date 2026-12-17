package com.dbboys.ui.component;

import javafx.beans.InvalidationListener;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.skin.ScrollBarSkin;

/**
 * JavaFX's default skin lets the thumb shrink to about 1.5 times the bar
 * breadth. Keep every scrollbar thumb at least 30px long while preserving its
 * proportional position along the track.
 */
public final class MinThumbScrollBarSkin extends ScrollBarSkin {

    static final double MIN_THUMB_LENGTH = 30.0;

    private final ScrollBar scrollBar;
    private final InvalidationListener relayout =
            observable -> getSkinnable().requestLayout();

    public MinThumbScrollBarSkin(ScrollBar scrollBar) {
        super(scrollBar);
        this.scrollBar = scrollBar;
        scrollBar.valueProperty().addListener(relayout);
        scrollBar.minProperty().addListener(relayout);
        scrollBar.maxProperty().addListener(relayout);
        scrollBar.visibleAmountProperty().addListener(relayout);
        scrollBar.orientationProperty().addListener(relayout);
    }

    @Override
    protected void layoutChildren(double x, double y, double width, double height) {
        super.layoutChildren(x, y, width, height);
        keepMinimumThumbLength();
    }

    private void keepMinimumThumbLength() {
        Node thumb = styledChild("thumb");
        Node track = styledChild("track");
        if (thumb == null || track == null) {
            return;
        }

        boolean vertical = scrollBar.getOrientation() == Orientation.VERTICAL;
        double trackLength = vertical ? track.getLayoutBounds().getHeight()
                : track.getLayoutBounds().getWidth();
        double minimum = Math.min(MIN_THUMB_LENGTH, trackLength);
        double current = vertical ? thumb.getLayoutBounds().getHeight()
                : thumb.getLayoutBounds().getWidth();
        if (minimum <= 0 || current >= minimum) {
            return;
        }

        double range = scrollBar.getMax() - scrollBar.getMin();
        double ratio = range > 0 && Double.isFinite(range)
                ? Math.max(0, Math.min(1,
                (scrollBar.getValue() - scrollBar.getMin()) / range))
                : 0;
        double travel = Math.max(0, trackLength - minimum);

        if (vertical) {
            thumb.resize(thumb.getLayoutBounds().getWidth(), minimum);
            thumb.setTranslateY(track.getLayoutY() + ratio * travel);
        } else {
            thumb.resize(minimum, thumb.getLayoutBounds().getHeight());
            thumb.setTranslateX(track.getLayoutX() + ratio * travel);
        }
    }

    private Node styledChild(String styleClass) {
        for (Node node : getChildren()) {
            if (node.getStyleClass().contains(styleClass)) {
                return node;
            }
        }
        return null;
    }

    @Override
    public void dispose() {
        scrollBar.valueProperty().removeListener(relayout);
        scrollBar.minProperty().removeListener(relayout);
        scrollBar.maxProperty().removeListener(relayout);
        scrollBar.visibleAmountProperty().removeListener(relayout);
        scrollBar.orientationProperty().removeListener(relayout);
        super.dispose();
    }
}
