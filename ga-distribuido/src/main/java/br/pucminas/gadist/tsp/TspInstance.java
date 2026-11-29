package br.pucminas.gadist.tsp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Instância TSPLIB EUC_2D com a matriz de distâncias já montada. */
public final class TspInstance {

    private static final Map<String, Long> KNOWN_OPTIMA = Map.of("berlin52", 7542L, "kroA100", 21282L);

    private final String name;
    private final int[][] dist;

    private TspInstance(String name, double[] x, double[] y) {
        this.name = name;
        int n = x.length;
        this.dist = new int[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                dist[i][j] = (int) Math.round(Math.hypot(x[i] - x[j], y[i] - y[j]));
            }
        }
    }

    public static TspInstance load(Path dir, String name) throws IOException {
        List<String> lines = Files.readAllLines(dir.resolve(name + ".tsp"));
        int dimension = -1;
        String weightType = null;
        int i = 0;
        for (; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.startsWith("NODE_COORD_SECTION")) {
                i++;
                break;
            }
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (key.equals("DIMENSION")) {
                dimension = Integer.parseInt(value);
            } else if (key.equals("EDGE_WEIGHT_TYPE")) {
                weightType = value;
            }
        }
        if (dimension <= 0 || !"EUC_2D".equals(weightType)) {
            throw new IOException(name + ": esperado EUC_2D com DIMENSION, veio " + weightType);
        }
        double[] x = new double[dimension];
        double[] y = new double[dimension];
        int read = 0;
        for (; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equals("EOF")) {
                break;
            }
            String[] parts = line.split("\\s+");
            int index = Integer.parseInt(parts[0]) - 1;
            x[index] = Double.parseDouble(parts[1]);
            y[index] = Double.parseDouble(parts[2]);
            read++;
        }
        if (read != dimension) {
            throw new IOException(name + ": " + read + " coordenadas para DIMENSION " + dimension);
        }
        return new TspInstance(name, x, y);
    }

    public String name() {
        return name;
    }

    public int size() {
        return dist.length;
    }

    public int distance(int a, int b) {
        return dist[a][b];
    }

    public long cost(int[] order) {
        long total = dist[order[order.length - 1]][order[0]];
        for (int i = 1; i < order.length; i++) {
            total += dist[order[i - 1]][order[i]];
        }
        return total;
    }

    public long optimum() {
        return knownOptimum(name);
    }

    /** Ótimo publicado na TSPLIB, ou -1 se a instância não estiver na tabela. */
    public static long knownOptimum(String name) {
        return KNOWN_OPTIMA.getOrDefault(name, -1L);
    }

    public double gap(long cost) {
        long opt = optimum();
        return opt <= 0 ? Double.NaN : (double) (cost - opt) / opt;
    }
}
