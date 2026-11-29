package br.pucminas.gadist.coord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import br.pucminas.gadist.coord.GlobalBest.Outcome;
import br.pucminas.gadist.tsp.Tour;
import org.junit.jupiter.api.Test;

class GlobalBestTest {

    private static Tour tour(long cost) {
        return new Tour(new int[] {0, 1}, cost);
    }

    @Test
    void lowerCostWins() {
        GlobalBest g = new GlobalBest();
        assertEquals(Outcome.IMPROVED, g.offer(1, 10, tour(100)));
        assertEquals(Outcome.IMPROVED, g.offer(2, 11, tour(90)));
        assertEquals(Outcome.UNCHANGED, g.offer(3, 12, tour(95)));
        assertEquals(90, g.best().cost());
        assertEquals(2, g.bestNode());
    }

    @Test
    void equalCostKeepsLogicallyFirst() {
        GlobalBest g = new GlobalBest();
        g.offer(1, 20, tour(100));
        Tour earlier = tour(100);
        assertEquals(Outcome.TIE_REPLACED, g.offer(2, 15, earlier));
        assertSame(earlier, g.best());
        assertEquals(Outcome.UNCHANGED, g.offer(3, 30, tour(100)));
        assertEquals(2, g.bestNode());
    }

    @Test
    void sameLamportAndCostBreaksTieByNodeId() {
        GlobalBest g = new GlobalBest();
        g.offer(3, 15, tour(100));
        assertEquals(Outcome.TIE_REPLACED, g.offer(1, 15, tour(100)));
        assertEquals(1, g.bestNode());
    }

    @Test
    void seededBestFromReplicaIsKeptUntilBeaten() {
        GlobalBest g = new GlobalBest();
        g.seed(2, 40, tour(80));
        assertEquals(80, g.best().cost());
        assertEquals(Outcome.UNCHANGED, g.offer(1, 50, tour(90)));
        assertEquals(Outcome.IMPROVED, g.offer(1, 51, tour(70)));
    }

    @Test
    void reportOlderThanLastAcceptedFromSameNodeIsStale() {
        GlobalBest g = new GlobalBest();
        g.offer(1, 20, tour(100));
        assertEquals(Outcome.STALE, g.offer(1, 19, tour(50)));
        assertEquals(100, g.best().cost());
        assertEquals(Outcome.IMPROVED, g.offer(2, 19, tour(50)), "outro nó tem relógio próprio");
    }
}
