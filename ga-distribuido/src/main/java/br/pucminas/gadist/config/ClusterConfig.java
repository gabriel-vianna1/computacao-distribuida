package br.pucminas.gadist.config;

import br.pucminas.gadist.ga.GaConfig;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/** Configuração estática, idêntica em todos os nós. Só nodes e instance são obrigatórios. */
public final class ClusterConfig {

    public record NodeAddress(int id, String host, int port) {
    }

    private final List<NodeAddress> nodes;
    private final String instance;
    private final GaConfig ga;
    private final int maxGenerations;
    private final int maxRoundsWithoutImprovement;
    private final int maxSeconds;
    private final int checkpointInterval;

    public ClusterConfig(Properties p) {
        this.nodes = parseNodes(required(p, "nodes"));
        this.instance = required(p, "instance");
        this.ga = new GaConfig(
                Integer.parseInt(p.getProperty("ga.population", "200")),
                Integer.parseInt(p.getProperty("ga.tournamentK", "5")),
                Double.parseDouble(p.getProperty("ga.crossoverRate", "0.9")),
                Double.parseDouble(p.getProperty("ga.mutationRate", "0.2")),
                Integer.parseInt(p.getProperty("ga.elitism", "2")),
                Integer.parseInt(p.getProperty("ga.migrationInterval", "50")),
                Integer.parseInt(p.getProperty("ga.migrationSize", "5")),
                Long.parseLong(p.getProperty("ga.seedBase", "42")),
                Integer.parseInt(p.getProperty("ga.generationDelayMs", "0")));
        this.maxGenerations = Integer.parseInt(p.getProperty("stop.maxGenerations", "5000"));
        this.maxRoundsWithoutImprovement = Integer.parseInt(p.getProperty("stop.noImprovementRounds", "10"));
        this.maxSeconds = Integer.parseInt(p.getProperty("stop.maxSeconds", "120"));
        this.checkpointInterval = Integer.parseInt(p.getProperty("ga.checkpointInterval", "250"));
    }

    public static ClusterConfig load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        }
        return new ClusterConfig(p);
    }

    private static String required(Properties p, String key) {
        String value = p.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("faltou " + key + " na configuração");
        }
        return value.trim();
    }

    /** Formato: 1@host:porta,2@host:porta */
    private static List<NodeAddress> parseNodes(String spec) {
        List<NodeAddress> out = new ArrayList<>();
        for (String item : spec.split(",")) {
            String s = item.trim();
            int at = s.indexOf('@');
            int colon = s.lastIndexOf(':');
            if (at <= 0 || colon <= at) {
                throw new IllegalArgumentException("nó inválido: " + s);
            }
            out.add(new NodeAddress(
                    Integer.parseInt(s.substring(0, at)),
                    s.substring(at + 1, colon),
                    Integer.parseInt(s.substring(colon + 1))));
        }
        out.sort(Comparator.comparingInt(NodeAddress::id));
        return List.copyOf(out);
    }

    public List<NodeAddress> nodes() {
        return nodes;
    }

    public NodeAddress node(int id) {
        return nodes.stream().filter(n -> n.id() == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("nó " + id + " não está na configuração"));
    }

    public String instance() {
        return instance;
    }

    public GaConfig ga() {
        return ga;
    }

    public int maxGenerations() {
        return maxGenerations;
    }

    public int maxRoundsWithoutImprovement() {
        return maxRoundsWithoutImprovement;
    }

    public int maxSeconds() {
        return maxSeconds;
    }

    /** A cada quantas gerações a ilha grava a população em disco. 0 desliga. */
    public int checkpointInterval() {
        return checkpointInterval;
    }
}
