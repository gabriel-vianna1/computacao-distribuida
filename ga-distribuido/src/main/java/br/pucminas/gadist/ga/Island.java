package br.pucminas.gadist.ga;

import br.pucminas.gadist.tsp.Tour;
import br.pucminas.gadist.tsp.TspInstance;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/** Loop de evolução de uma ilha, em thread própria. A população só é tocada por essa thread. */
public final class Island {

    public interface Listener {
        Listener NOOP = new Listener() {
        };

        default void onNewBest(int generation, Tour best) {
        }

        default void onMigration(int generation, List<Tour> best) {
        }

        default void onProgress(int generation, Tour best, double avgCost) {
        }

        default void onCheckpoint(Snapshot snapshot) {
        }
    }

    /** População inteira numa geração: é o que vai para o checkpoint em disco. */
    public record Snapshot(int generation, List<Tour> population) {
    }

    private static final Comparator<Tour> BY_COST = Comparator.comparingLong(Tour::cost);

    private final TspInstance tsp;
    private final GaConfig params;
    private final Listener listener;
    private final int checkpointInterval;
    private final Random rnd;
    private final MigrationBuffer buffer = new MigrationBuffer();
    private final long startedAtMs = System.currentTimeMillis();

    private List<Tour> population;
    private volatile Tour best;
    private volatile int generation;
    private volatile boolean running;
    private Thread thread;

    public Island(TspInstance tsp, GaConfig params, int nodeId, Listener listener) {
        this(tsp, params, nodeId, listener, 0, null);
    }

    /**
     * @param checkpointInterval a cada quantas gerações chamar {@link Listener#onCheckpoint}; 0 desliga
     * @param resumeFrom checkpoint de onde continuar, ou null para começar com população aleatória
     */
    public Island(TspInstance tsp, GaConfig params, int nodeId, Listener listener, int checkpointInterval,
            Snapshot resumeFrom) {
        this.tsp = tsp;
        this.params = params;
        this.listener = listener;
        this.checkpointInterval = checkpointInterval;
        if (resumeFrom != null) {
            // Semente diferente da original, para não repetir as mesmas escolhas aleatórias de novo.
            this.rnd = new Random(params.seedBase() + nodeId + 31L * resumeFrom.generation());
            this.population = new ArrayList<>(resumeFrom.population());
            this.generation = resumeFrom.generation();
        } else {
            this.rnd = new Random(params.seedBase() + nodeId);
            this.population = new ArrayList<>(params.population());
            for (int i = 0; i < params.population(); i++) {
                int[] order = Operators.randomPermutation(tsp.size(), rnd);
                population.add(new Tour(order, tsp.cost(order)));
            }
        }
        population.sort(BY_COST);
        this.best = population.get(0);
    }

    public void start() {
        running = true;
        thread = new Thread(this::run, "ilha");
        thread.setDaemon(true);
        thread.start();
    }

    private void run() {
        try {
            while (running) {
                step();
                if (params.generationDelayMs() > 0) {
                    Thread.sleep(params.generationDelayMs());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Uma geração completa. Público para rodar o GA sem thread e sem rede. */
    public void step() {
        incorporate(buffer.drain());

        List<Tour> next = new ArrayList<>(params.population());
        for (int i = 0; i < params.elitism(); i++) {
            next.add(population.get(i));
        }
        while (next.size() < params.population()) {
            next.add(breed());
        }
        next.sort(BY_COST);
        population = next;
        generation++;

        if (population.get(0).cost() < best.cost()) {
            best = population.get(0);
            listener.onNewBest(generation, best);
        }
        if (generation % params.migrationInterval() == 0) {
            listener.onMigration(generation, List.copyOf(population.subList(0, params.migrationSize())));
            listener.onProgress(generation, best, averageCost());
        }
        if (checkpointInterval > 0 && generation % checkpointInterval == 0) {
            listener.onCheckpoint(new Snapshot(generation, List.copyOf(population)));
        }
    }

    private Tour breed() {
        Tour a = Operators.tournament(population, params.tournamentK(), rnd);
        int[] child;
        if (rnd.nextDouble() < params.crossoverRate()) {
            Tour b = Operators.tournament(population, params.tournamentK(), rnd);
            child = Operators.orderCrossover(a.order(), b.order(), rnd);
        } else {
            child = a.order().clone();
        }
        if (rnd.nextDouble() < params.mutationRate()) {
            Operators.invertSegment(child, rnd);
        }
        return new Tour(child, tsp.cost(child));
    }

    /** Os migrantes tomam o lugar dos piores indivíduos. */
    void incorporate(List<Tour> migrants) {
        if (migrants.isEmpty()) {
            return;
        }
        int keep = Math.max(0, population.size() - migrants.size());
        List<Tour> merged = new ArrayList<>(population.subList(0, keep));
        merged.addAll(migrants.subList(0, Math.min(migrants.size(), population.size())));
        merged.sort(BY_COST);
        population = merged;
        if (population.get(0).cost() < best.cost()) {
            best = population.get(0);
        }
    }

    private double averageCost() {
        return population.stream().mapToLong(Tour::cost).average().orElse(0);
    }

    /**
     * Aceita só permutações válidas e recalcula o custo: um nó com defeito não consegue injetar
     * uma rota quebrada nem um custo falso. Devolve quantos migrantes foram aceitos.
     */
    public int receiveMigrants(List<Tour> migrants) {
        List<Tour> valid = new ArrayList<>(migrants.size());
        for (Tour t : migrants) {
            if (Tour.isPermutation(t.order(), tsp.size())) {
                valid.add(new Tour(t.order(), tsp.cost(t.order())));
            }
        }
        buffer.offer(valid);
        return valid.size();
    }

    /** Pede a parada e espera a geração corrente terminar. */
    public void stop() {
        running = false;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public Tour best() {
        return best;
    }

    public int generation() {
        return generation;
    }

    public long elapsedMs() {
        return System.currentTimeMillis() - startedAtMs;
    }

    Tour worst() {
        return population.get(population.size() - 1);
    }

    List<Tour> population() {
        return population;
    }
}
