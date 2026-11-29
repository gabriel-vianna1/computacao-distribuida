package br.pucminas.gadist.net;

import br.pucminas.gadist.clock.EventLog;
import br.pucminas.gadist.clock.LamportClock;
import br.pucminas.gadist.config.ClusterConfig;
import br.pucminas.gadist.rpc.Header;
import br.pucminas.gadist.rpc.NodeGrpc;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import io.grpc.Context;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Stubs assíncronos para os outros nós, com deadline em toda chamada e controle de nós suspeitos. */
public final class PeerClients {

    private static final Logger log = LoggerFactory.getLogger(PeerClients.class);
    private static final long DEADLINE_MS = 1000;

    private final LamportClock clock;
    private final EventLog events;
    private final Map<Integer, ManagedChannel> channels = new LinkedHashMap<>();
    private final Map<Integer, NodeGrpc.NodeFutureStub> stubs = new LinkedHashMap<>();
    private final List<Integer> ring;
    private final Set<Integer> suspects = ConcurrentHashMap.newKeySet();
    private final Consumer<Header> onReplyHeader;
    private final FaultInjection faults;

    public PeerClients(ClusterConfig config, int selfId, LamportClock clock, EventLog events,
            FaultInjection faults, Consumer<Header> onReplyHeader) {
        this.faults = faults;
        this.clock = clock;
        this.events = events;
        this.onReplyHeader = onReplyHeader;
        List<Integer> after = new ArrayList<>();
        List<Integer> before = new ArrayList<>();
        for (ClusterConfig.NodeAddress n : config.nodes()) {
            if (n.id() == selfId) {
                continue;
            }
            ManagedChannel channel = Grpc.newChannelBuilderForAddress(
                    n.host(), n.port(), InsecureChannelCredentials.create()).build();
            channels.put(n.id(), channel);
            stubs.put(n.id(), NodeGrpc.newFutureStub(channel));
            (n.id() > selfId ? after : before).add(n.id());
        }
        after.addAll(before);
        this.ring = List.copyOf(after);
    }

    /** Os outros nós na ordem do anel, a partir do sucessor deste nó. */
    public List<Integer> ring() {
        return ring;
    }

    public <T> void call(int peer, Function<NodeGrpc.NodeFutureStub, ListenableFuture<T>> rpc,
            Function<T, Header> headerOf, Consumer<T> onReply, Consumer<Throwable> onFailure) {
        if (faults.isPartitioned(peer)) {
            onFailure.accept(Status.UNAVAILABLE.withDescription("particao simulada").asRuntimeException());
            return;
        }
        NodeGrpc.NodeFutureStub stub = stubs.get(peer).withDeadlineAfter(DEADLINE_MS, TimeUnit.MILLISECONDS);
        // Sem isto, um envio feito de dentro de um handler herda o contexto da requisição recebida
        // e é cancelado assim que ela termina.
        Context previous = Context.ROOT.attach();
        ListenableFuture<T> future;
        try {
            future = rpc.apply(stub);
        } finally {
            Context.ROOT.detach(previous);
        }
        Futures.addCallback(future, new FutureCallback<>() {
            @Override
            public void onSuccess(T reply) {
                onReplyHeader.accept(headerOf.apply(reply));
                onReply.accept(reply);
            }

            @Override
            public void onFailure(Throwable t) {
                onFailure.accept(t);
            }
        }, MoreExecutors.directExecutor());
    }

    public boolean isSuspect(int peer) {
        return suspects.contains(peer);
    }

    public void markSuspect(int peer) {
        // Sem isto o canal pode ficar até 2 min no backoff de reconexão depois que o nó volta.
        channels.get(peer).resetConnectBackoff();
        if (suspects.add(peer)) {
            log.warn("no {} suspeito", peer);
            events.event(clock.tick(), "NODE_SUSPECT", "no " + peer);
        }
    }

    public void markAlive(int peer) {
        if (suspects.remove(peer)) {
            log.info("no {} voltou", peer);
            channels.get(peer).resetConnectBackoff();
            events.event(clock.tick(), "NODE_RECOVERED", "no " + peer);
        }
    }

    public void shutdown() {
        channels.values().forEach(ManagedChannel::shutdownNow);
    }
}
