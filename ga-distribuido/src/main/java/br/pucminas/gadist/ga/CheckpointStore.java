package br.pucminas.gadist.ga;

import br.pucminas.gadist.rpc.Checkpoint;
import br.pucminas.gadist.rpc.Individual;
import br.pucminas.gadist.tsp.Tour;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Grava e lê o checkpoint da população de uma ilha: checkpoints/node-&lt;id&gt;.ckpt. */
public final class CheckpointStore {

    private CheckpointStore() {
    }

    public static Path file(Path dir, int nodeId) {
        return dir.resolve("node-" + nodeId + ".ckpt");
    }

    /** Escreve num arquivo temporário e renomeia, para um crash no meio nunca deixar um checkpoint pela metade. */
    public static void save(Path dir, int nodeId, String jobId, Island.Snapshot snapshot) throws IOException {
        Files.createDirectories(dir);
        Checkpoint.Builder b = Checkpoint.newBuilder()
                .setJobId(jobId).setGeneration(snapshot.generation()).setSavedAtMs(System.currentTimeMillis());
        for (Tour t : snapshot.population()) {
            Individual.Builder ind = Individual.newBuilder().setCost(t.cost());
            for (int city : t.order()) {
                ind.addTour(city);
            }
            b.addPopulation(ind);
        }
        Path tmp = dir.resolve("node-" + nodeId + ".ckpt.tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            b.build().writeTo(out);
        }
        Files.move(tmp, file(dir, nodeId), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Devolve o checkpoint só se for deste job e da mesma instância (n cidades). */
    public static Optional<Island.Snapshot> load(Path dir, int nodeId, String jobId, int cities) {
        Path file = file(dir, nodeId);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        Checkpoint ckpt;
        try (InputStream in = Files.newInputStream(file)) {
            ckpt = Checkpoint.parseFrom(in);
        } catch (IOException corrupt) {
            return Optional.empty();
        }
        if (!ckpt.getJobId().equals(jobId) || ckpt.getPopulationCount() == 0) {
            return Optional.empty();
        }
        List<Tour> population = new ArrayList<>(ckpt.getPopulationCount());
        for (Individual ind : ckpt.getPopulationList()) {
            int[] order = ind.getTourList().stream().mapToInt(Integer::intValue).toArray();
            if (!Tour.isPermutation(order, cities)) {
                return Optional.empty();
            }
            population.add(new Tour(order, ind.getCost()));
        }
        return Optional.of(new Island.Snapshot(ckpt.getGeneration(), population));
    }
}
