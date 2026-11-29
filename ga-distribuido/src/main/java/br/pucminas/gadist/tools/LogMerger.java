package br.pucminas.gadist.tools;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Junta os logs dos nós em uma linha do tempo ordenada por (lamport, nodeId). */
public final class LogMerger {

    public record Event(long lamport, int node, String type, String detail, long wallMs, int peer, long msgLamport) {
    }

    /**
     * @param missingSends recebimentos cujo envio não está nos logs
     * @param causalViolations recebimentos que ficaram antes do envio na ordem Lamport
     * @param wallClockInversions recebimentos que os relógios de parede colocariam antes do envio
     */
    public record Report(List<Event> timeline, int migrationsChecked, int missingSends, int causalViolations,
            int wallClockInversions) {
    }

    private static final String SEND = "MIGRATION_SEND";
    private static final String RECV = "MIGRATION_RECV";

    private LogMerger() {
    }

    public static Report merge(Path dir) throws IOException {
        List<Event> events = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "node-*.jsonl")) {
            for (Path file : files) {
                for (String line : Files.readAllLines(file)) {
                    if (!line.isBlank()) {
                        parse(line, events);
                    }
                }
            }
        }
        events.sort(Comparator.comparingLong(Event::lamport).thenComparingInt(Event::node));
        return check(events);
    }

    private static void parse(String line, List<Event> out) {
        JsonObject o;
        try {
            o = JsonParser.parseString(line).getAsJsonObject();
        } catch (RuntimeException partialLine) {
            return; // nó morto no meio de uma escrita
        }
        out.add(new Event(
                o.get("lamport").getAsLong(),
                o.get("node").getAsInt(),
                o.get("type").getAsString(),
                o.get("detail").getAsString(),
                o.get("wallMs").getAsLong(),
                o.has("peer") ? o.get("peer").getAsInt() : -1,
                o.has("msgLamport") ? o.get("msgLamport").getAsLong() : -1));
    }

    private static Report check(List<Event> timeline) {
        Map<String, Integer> sendPosition = new HashMap<>();
        for (int i = 0; i < timeline.size(); i++) {
            Event e = timeline.get(i);
            if (e.type().equals(SEND)) {
                sendPosition.put(e.node() + ">" + e.peer() + "@" + e.msgLamport(), i);
            }
        }
        int checked = 0;
        int missing = 0;
        int violations = 0;
        int inversions = 0;
        for (int i = 0; i < timeline.size(); i++) {
            Event recv = timeline.get(i);
            if (!recv.type().equals(RECV)) {
                continue;
            }
            checked++;
            Integer position = sendPosition.get(recv.peer() + ">" + recv.node() + "@" + recv.msgLamport());
            if (position == null) {
                missing++;
                continue;
            }
            if (position > i) {
                violations++;
            }
            if (recv.wallMs() < timeline.get(position).wallMs()) {
                inversions++;
            }
        }
        return new Report(timeline, checked, missing, violations, inversions);
    }

    /** Grava timeline.txt no diretório e imprime o resumo. Retorna falso se a causalidade quebrou. */
    public static boolean run(Path dir) throws IOException {
        Report report = merge(dir);
        List<String> lines = new ArrayList<>();
        for (Event e : report.timeline()) {
            lines.add(String.format("%8d  no %d  %-16s %s  (parede %d)",
                    e.lamport(), e.node(), e.type(), e.detail(), e.wallMs()));
        }
        Path output = dir.resolve("timeline.txt");
        Files.write(output, lines);
        System.out.println(report.timeline().size() + " eventos em " + output);
        System.out.println("migracoes conferidas: " + report.migrationsChecked());
        System.out.println("  envio ausente nos logs: " + report.missingSends());
        System.out.println("  recebimento antes do envio (Lamport): " + report.causalViolations());
        System.out.println("  recebimento antes do envio (relogio de parede): " + report.wallClockInversions());
        return report.causalViolations() == 0;
    }
}
