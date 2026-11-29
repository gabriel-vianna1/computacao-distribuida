package br.pucminas.gadist;

import br.pucminas.gadist.config.ClusterConfig;
import br.pucminas.gadist.tools.LogMerger;
import br.pucminas.gadist.tools.PerfReport;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Uso:
 *   --id=N [--config=config/cluster.properties] [--instances=instances] [--logs=logs]
 *          [--checkpoints=checkpoints] [--clock-skew-ms=N] [--exit-after-job]
 *   --merge-logs DIR
 *   --perf-report DIR
 */
public final class Main {

    private static final long EXIT_DELAY_MS = 3000;

    private Main() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length >= 1 && args[0].equals("--merge-logs")) {
            boolean ok = LogMerger.run(Path.of(args.length > 1 ? args[1] : "logs"));
            System.exit(ok ? 0 : 1);
        }
        if (args.length >= 1 && args[0].equals("--perf-report")) {
            System.out.println(PerfReport.run(Path.of(args.length > 1 ? args[1] : "logs/desempenho")));
            System.exit(0);
        }
        Map<String, String> options = parse(args);
        if (!options.containsKey("id")) {
            System.err.println("informe o ID do no: --id=N");
            System.exit(2);
        }
        int id = Integer.parseInt(options.get("id"));
        ClusterConfig config = ClusterConfig.load(Path.of(options.getOrDefault("config", "config/cluster.properties")));
        boolean exitAfterJob = options.containsKey("exit-after-job");
        CountDownLatch done = new CountDownLatch(1);

        Node node = new Node(id, config,
                Path.of(options.getOrDefault("instances", "instances")),
                Path.of(options.getOrDefault("logs", "logs")),
                Path.of(options.getOrDefault("checkpoints", "checkpoints")),
                Long.parseLong(options.getOrDefault("clock-skew-ms", "0")),
                result -> done.countDown());
        node.start();
        Runtime.getRuntime().addShutdownHook(new Thread(node::shutdown));

        done.await();
        if (exitAfterJob) {
            Thread.sleep(EXIT_DELAY_MS); // dá tempo de o líder coletar os resultados
            System.exit(0);
        }
        Thread.currentThread().join();
    }

    private static Map<String, String> parse(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (String arg : args) {
            if (!arg.startsWith("--")) {
                throw new IllegalArgumentException("argumento desconhecido: " + arg);
            }
            int eq = arg.indexOf('=');
            if (eq < 0) {
                options.put(arg.substring(2), "");
            } else {
                options.put(arg.substring(2, eq), arg.substring(eq + 1));
            }
        }
        return options;
    }
}
