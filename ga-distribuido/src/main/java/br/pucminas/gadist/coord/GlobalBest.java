package br.pucminas.gadist.coord;

import br.pucminas.gadist.tsp.Tour;
import java.util.HashMap;
import java.util.Map;

/** Melhor global do líder. Usa o Lamport para desempatar e para descartar relatórios atrasados. */
public final class GlobalBest {

    public enum Outcome { STALE, IMPROVED, TIE_REPLACED, UNCHANGED }

    private final Map<Integer, Long> lastLamportByNode = new HashMap<>();
    private Tour best;
    private long bestLamport;
    private int bestNode;

    public Outcome offer(int nodeId, long lamport, Tour candidate) {
        Long last = lastLamportByNode.get(nodeId);
        if (last != null && lamport < last) {
            return Outcome.STALE;
        }
        lastLamportByNode.put(nodeId, lamport);
        if (best == null || candidate.cost() < best.cost()) {
            replace(nodeId, lamport, candidate);
            return Outcome.IMPROVED;
        }
        boolean sameCost = candidate.cost() == best.cost();
        boolean logicallyFirst = lamport < bestLamport || (lamport == bestLamport && nodeId < bestNode);
        if (sameCost && logicallyFirst) {
            replace(nodeId, lamport, candidate);
            return Outcome.TIE_REPLACED;
        }
        return Outcome.UNCHANGED;
    }

    /** Ponto de partida vindo da réplica do líder anterior. */
    public void seed(int nodeId, long lamport, Tour tour) {
        replace(nodeId, lamport, tour);
    }

    private void replace(int nodeId, long lamport, Tour candidate) {
        best = candidate;
        bestLamport = lamport;
        bestNode = nodeId;
    }

    public Tour best() {
        return best;
    }

    public int bestNode() {
        return bestNode;
    }

    public long bestLamport() {
        return bestLamport;
    }
}
