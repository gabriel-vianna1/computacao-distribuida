package br.pucminas.gadist.ga;

import br.pucminas.gadist.tsp.Tour;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Fila thread-safe entre o servidor gRPC, que recebe migrantes, e a thread da ilha. */
public final class MigrationBuffer {

    private final ConcurrentLinkedQueue<Tour> queue = new ConcurrentLinkedQueue<>();

    public void offer(List<Tour> migrants) {
        queue.addAll(migrants);
    }

    public List<Tour> drain() {
        List<Tour> out = new ArrayList<>();
        Tour t;
        while ((t = queue.poll()) != null) {
            out.add(t);
        }
        return out;
    }
}
