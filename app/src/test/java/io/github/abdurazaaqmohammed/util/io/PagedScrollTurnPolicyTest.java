package io.github.abdurazaaqmohammed.util.io;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Verifies the seamless page-turn edge rules. */
public class PagedScrollTurnPolicyTest {

    private static final int MAX = 10000;
    private static final int THRESHOLD = 12;

    @Test
    public void bottomEdgeTurnsNextAndFiresOnce() {
        PagedScrollTurnPolicy policy = new PagedScrollTurnPolicy(THRESHOLD);

        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX / 2, MAX));
        assertEquals(PagedScrollTurnPolicy.NEXT, policy.evaluate(MAX, MAX));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX, MAX));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX - THRESHOLD, MAX));
    }

    @Test
    public void topEdgeTurnsPreviousAndFiresOnce() {
        PagedScrollTurnPolicy policy = new PagedScrollTurnPolicy(THRESHOLD);

        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX / 2, MAX));
        assertEquals(PagedScrollTurnPolicy.PREVIOUS, policy.evaluate(0, MAX));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(0, MAX));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(THRESHOLD, MAX));
    }

    @Test
    public void turnNeedsScrollingAwayFirst() {
        PagedScrollTurnPolicy policy = new PagedScrollTurnPolicy(THRESHOLD);

        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(0, MAX));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX / 4, MAX));
        assertEquals(PagedScrollTurnPolicy.PREVIOUS, policy.evaluate(0, MAX));
        policy.reset();

        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX, MAX));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX / 4, MAX));
        assertEquals(PagedScrollTurnPolicy.NEXT, policy.evaluate(MAX, MAX));
    }

    @Test
    public void rearmNeedsTwiceTheThreshold() {
        PagedScrollTurnPolicy policy = new PagedScrollTurnPolicy(THRESHOLD);

        policy.evaluate(MAX / 2, MAX);
        assertEquals(PagedScrollTurnPolicy.NEXT, policy.evaluate(MAX, MAX));

        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX - THRESHOLD, MAX));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX, MAX));

        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX - THRESHOLD * 2 - 1, MAX));
        assertEquals(PagedScrollTurnPolicy.NEXT, policy.evaluate(MAX, MAX));
    }

    @Test
    public void contentThatFitsNeverTurns() {
        PagedScrollTurnPolicy policy = new PagedScrollTurnPolicy(THRESHOLD);

        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(0, 0));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(0, -5));
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(MAX, 0));
    }

    @Test
    public void resetBlocksImmediateOppositeTurn() {
        PagedScrollTurnPolicy policy = new PagedScrollTurnPolicy(THRESHOLD);
        policy.evaluate(MAX / 2, MAX);
        assertEquals(PagedScrollTurnPolicy.NEXT, policy.evaluate(MAX, MAX));

        policy.reset();
        assertEquals(PagedScrollTurnPolicy.NONE, policy.evaluate(0, MAX));
    }

    @Test
    public void thresholdBelowOnePixelIsRaised() {
        assertEquals(1, new PagedScrollTurnPolicy(0).thresholdPx());
        assertEquals(1, new PagedScrollTurnPolicy(-40).thresholdPx());
        assertEquals(THRESHOLD, new PagedScrollTurnPolicy(THRESHOLD).thresholdPx());
    }
}
