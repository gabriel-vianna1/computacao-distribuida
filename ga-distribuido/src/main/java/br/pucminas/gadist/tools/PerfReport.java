package br.pucminas.gadist.tools;

import br.pucminas.gadist.tsp.TspInstance;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Properties;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lê as execuções geradas por scripts/desempenho.sh (uma pasta n&lt;N&gt;-s&lt;semente&gt; por execução)
 * e resume qualidade, vazão e tempo até atingir cada gap alvo, comparando N nós com 1 nó.
 */
public final class PerfReport {

    /** Gaps alvo, em fração do ótimo. */
    static final double[] TARGETS = {0.10, 0.075, 0.05};

    public record Run(int nodes, String seed, long cost, double gap, double seconds, long generations,
            double[] secondsToTarget) {

        double generationsPerSecond() {
            return generations / seconds;
        }
    }

    private static final Pattern RUN_DIR = Pattern.compile("n(\\d+)-s(\\w+)");
    private static final Pattern COST = Pattern.compile("custo (\\d+)");
    private static final Pattern GEN = Pattern.compile("gen (\\d+)");

    private PerfReport() {
    }

    public static List<Run> load(Path dir) throws IOException {
        List<Run> runs = new ArrayList<>();
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(dir, Files::isDirectory)) {
            for (Path runDir : dirs) {
                Matcher m = RUN_DIR.matcher(runDir.getFileName().toString());
                if (m.matches()) {
                    Run r = parseRun(runDir, Integer.parseInt(m.group(1)), m.group(2));
                    if (r != null) {
                        runs.add(r);
                    }
                }
            }
        }
        runs.sort((a, b) -> a.nodes() != b.nodes() ? Integer.compare(a.nodes(), b.nodes())
                : a.seed().compareTo(b.seed()));
        return runs;
    }

    private static Run parseRun(Path runDir, int nodes, String seed) throws IOException {
        long optimum = TspInstance.knownOptimum(instanceOf(runDir));
        List<LogMerger.Event> events = LogMerger.merge(runDir).timeline();
        long start = -1;
        long end = -1;
        long finalCost = -1;
        long generations = 0;
        List<long[]> bests = new ArrayList<>(); // {wallMs, custo}
        for (LogMerger.Event e : events) {
            switch (e.type()) {
                case "JOB_START" -> start = e.wallMs();
                case "GLOBAL_BEST" -> bests.add(new long[] {e.wallMs(), number(COST, e.detail())});
                case "JOB_END" -> {
                    end = e.wallMs();
                    finalCost = number(COST, e.detail());
                }
                case "ISLAND_STOP" -> generations += Math.max(0, number(GEN, e.detail()));
                default -> { }
            }
        }
        if (start < 0 || end < 0 || finalCost < 0 || optimum <= 0) {
            return null; // execução incompleta
        }
        double[] toTarget = new double[TARGETS.length];
        for (int i = 0; i < TARGETS.length; i++) {
            toTarget[i] = Double.NaN;
            for (long[] b : bests) {
                if ((double) (b[1] - optimum) / optimum <= TARGETS[i]) {
                    toTarget[i] = (b[0] - start) / 1000.0;
                    break;
                }
            }
        }
        return new Run(nodes, seed, finalCost, (double) (finalCost - optimum) / optimum, (end - start) / 1000.0,
                generations, toTarget);
    }

    private static String instanceOf(Path runDir) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(runDir.resolve("cluster.properties"))) {
            p.load(r);
        }
        return p.getProperty("instance", "").trim();
    }

    private static long number(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    /** Grava desempenho.csv e desempenho.md na pasta e devolve o resumo em Markdown. */
    public static String run(Path dir) throws IOException {
        List<Run> runs = load(dir);
        Files.write(dir.resolve("desempenho.csv"), csv(runs));
        String md = summary(runs);
        Files.writeString(dir.resolve("desempenho.md"), md);
        return md;
    }

    static List<String> csv(List<Run> runs) {
        List<String> lines = new ArrayList<>();
        StringBuilder header = new StringBuilder("nos,semente,custo,gap_pct,segundos,geracoes_total,geracoes_por_s");
        for (double t : TARGETS) {
            header.append(",s_ate_gap_").append(fmt(t * 100));
        }
        lines.add(header.toString());
        for (Run r : runs) {
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%d,%s,%d,%.3f,%.2f,%d,%.1f",
                    r.nodes(), r.seed(), r.cost(), r.gap() * 100, r.seconds(), r.generations(),
                    r.generationsPerSecond()));
            for (double s : r.secondsToTarget()) {
                line.append(',').append(Double.isNaN(s) ? "" : String.format(Locale.ROOT, "%.2f", s));
            }
            lines.add(line.toString());
        }
        return lines;
    }

    static String summary(List<Run> runs) {
        Map<Integer, List<Run>> byNodes = new TreeMap<>();
        for (Run r : runs) {
            byNodes.computeIfAbsent(r.nodes(), k -> new ArrayList<>()).add(r);
        }
        List<Run> base = byNodes.get(1);
        double baseRate = base == null ? Double.NaN : mean(base.stream().mapToDouble(Run::generationsPerSecond));

        StringBuilder md = new StringBuilder();
        md.append("| Nós | Execuções | Gap final médio | Desvio | Gerações/s (total) | Vazão relativa |\n");
        md.append("|---|---|---|---|---|---|\n");
        for (var entry : byNodes.entrySet()) {
            List<Run> rs = entry.getValue();
            double rate = mean(rs.stream().mapToDouble(Run::generationsPerSecond));
            md.append(String.format(Locale.ROOT, "| %d | %d | %.2f%% | %.2f | %.0f | %sx |\n",
                    entry.getKey(), rs.size(), mean(rs.stream().mapToDouble(Run::gap)) * 100,
                    stddev(rs.stream().mapToDouble(Run::gap).toArray()) * 100, rate, fmt(rate / baseRate)));
        }

        md.append("\nTempo até o melhor global atingir cada gap alvo (média das execuções que atingiram):\n\n");
        md.append("| Nós |");
        for (double t : TARGETS) {
            md.append(" gap ≤ ").append(fmt(t * 100)).append("% |");
        }
        md.append("\n|---|");
        md.append("---|".repeat(TARGETS.length)).append('\n');
        for (var entry : byNodes.entrySet()) {
            md.append("| ").append(entry.getKey()).append(" |");
            for (int i = 0; i < TARGETS.length; i++) {
                md.append(' ').append(targetCell(entry.getValue(), base, i)).append(" |");
            }
            md.append('\n');
        }
        md.append("\nSpeedup = tempo médio com 1 nó ÷ tempo médio com N nós, só quando todas as execuções dos dois lados ")
                .append("atingiram o alvo. \"a/b\" é quantas das b execuções atingiram o alvo.\n");
        return md.toString();
    }

    private static String targetCell(List<Run> runs, List<Run> base, int target) {
        double[] reached = runs.stream().mapToDouble(r -> r.secondsToTarget()[target])
                .filter(s -> !Double.isNaN(s)).toArray();
        if (reached.length == 0) {
            return "não atingiu (0/" + runs.size() + ")";
        }
        double mean = mean(java.util.Arrays.stream(reached));
        String cell = String.format(Locale.ROOT, "%.1f s (%d/%d)", mean, reached.length, runs.size());
        if (base != null && reached.length == runs.size()) {
            double[] baseReached = base.stream().mapToDouble(r -> r.secondsToTarget()[target])
                    .filter(s -> !Double.isNaN(s)).toArray();
            if (baseReached.length == base.size()) {
                cell += ", speedup " + fmt(mean(java.util.Arrays.stream(baseReached)) / mean) + "x";
            }
        }
        return cell;
    }

    private static double mean(java.util.stream.DoubleStream values) {
        OptionalDouble m = values.average();
        return m.isPresent() ? m.getAsDouble() : Double.NaN;
    }

    private static double stddev(double[] values) {
        if (values.length < 2) {
            return 0;
        }
        double m = mean(java.util.Arrays.stream(values));
        double sum = 0;
        for (double v : values) {
            sum += (v - m) * (v - m);
        }
        return Math.sqrt(sum / (values.length - 1));
    }

    private static String fmt(double v) {
        if (Double.isNaN(v)) {
            return "-";
        }
        String s = String.format(Locale.ROOT, "%.2f", v);
        return s.endsWith(".00") ? s.substring(0, s.length() - 3) : s.replaceAll("0$", "");
    }
}
