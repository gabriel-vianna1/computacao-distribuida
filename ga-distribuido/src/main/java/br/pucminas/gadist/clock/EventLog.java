package br.pucminas.gadist.clock;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/** Escreve logs/node-&lt;id&gt;.jsonl, um evento por linha. */
public final class EventLog implements AutoCloseable {

    /** Valor de peer/msgLamport em eventos que não são envio nem recebimento de mensagem. */
    public static final long NONE = -1;

    private final Gson gson = new Gson();
    private final int nodeId;
    private final long clockSkewMs;
    private final BufferedWriter out;
    private boolean closed;

    public EventLog(Path dir, int nodeId, long clockSkewMs) throws IOException {
        Files.createDirectories(dir);
        this.nodeId = nodeId;
        this.clockSkewMs = clockSkewMs;
        this.out = Files.newBufferedWriter(file(dir, nodeId),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public static Path file(Path dir, int nodeId) {
        return dir.resolve("node-" + nodeId + ".jsonl");
    }

    /** Último Lamport gravado por este nó, para retomar o relógio depois de um reinício. */
    public static long lastLamport(Path dir, int nodeId) throws IOException {
        Path file = file(dir, nodeId);
        if (!Files.exists(file)) {
            return 0;
        }
        List<String> lines = Files.readAllLines(file);
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (!lines.get(i).isBlank()) {
                try {
                    return JsonParser.parseString(lines.get(i)).getAsJsonObject().get("lamport").getAsLong();
                } catch (RuntimeException partialLine) {
                    // o processo pode ter morrido no meio de uma escrita; vale a linha anterior
                }
            }
        }
        return 0;
    }

    public void event(long lamport, String type, String detail) {
        message(lamport, type, detail, NONE, NONE);
    }

    /** Envio ou recebimento: peer é o outro nó e msgLamport é o Lamport carimbado no envio. */
    public synchronized void message(long lamport, String type, String detail, long peer, long msgLamport) {
        if (closed) {
            return; // respostas de RPC ainda podem chegar enquanto o nó desliga
        }
        JsonObject line = new JsonObject();
        line.addProperty("lamport", lamport);
        line.addProperty("node", nodeId);
        line.addProperty("type", type);
        line.addProperty("detail", detail);
        line.addProperty("wallMs", System.currentTimeMillis() + clockSkewMs);
        if (peer != NONE) {
            line.addProperty("peer", peer);
            line.addProperty("msgLamport", msgLamport);
        }
        try {
            out.write(gson.toJson(line));
            out.newLine();
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        closed = true;
        out.close();
    }
}
