package br.pucminas.gadist.election;

import br.pucminas.gadist.clock.EventLog;
import br.pucminas.gadist.clock.LamportClock;
import br.pucminas.gadist.net.PeerClients;
import br.pucminas.gadist.rpc.Ack;
import br.pucminas.gadist.rpc.CoordinatorMsg;
import br.pucminas.gadist.rpc.ElectionMsg;
import br.pucminas.gadist.rpc.ElectionReply;
import br.pucminas.gadist.rpc.Header;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Algoritmo Bully com época. Nenhuma chamada de rede acontece com o lock na mão. */
public final class BullyElection {

    public interface Listener {
        void onLeaderChanged(int leaderId, long epoch);

        void onCoordinatorAck(Ack ack);
    }

    public static final int NO_LEADER = -1;

    private static final Logger log = LoggerFactory.getLogger(BullyElection.class);
    private static final long ANSWER_TIMEOUT_MS = 1500;
    private static final long COORDINATOR_TIMEOUT_MS = 4000;

    private final int selfId;
    private final List<Integer> higher;
    private final List<Integer> others;
    private final LamportClock clock;
    private final EventLog events;
    private final PeerClients peers;
    private final ScheduledExecutorService scheduler;
    private final Supplier<Header> header;
    private final Listener listener;

    private final ReentrantLock lock = new ReentrantLock();
    private int leaderId = NO_LEADER;
    private long epoch;
    /** Maior época vista em qualquer cabeçalho. Um nó que reiniciou aprende a época por aqui. */
    private long seenEpoch;
    private boolean electionInProgress;
    private boolean answered;
    /** Identifica a eleição corrente, para timeouts de eleições antigas não terem efeito. */
    private long round;

    public BullyElection(int selfId, List<Integer> others, LamportClock clock, EventLog events, PeerClients peers,
            ScheduledExecutorService scheduler, Supplier<Header> header, Listener listener) {
        this.selfId = selfId;
        this.others = others;
        this.higher = others.stream().filter(id -> id > selfId).toList();
        this.clock = clock;
        this.events = events;
        this.peers = peers;
        this.scheduler = scheduler;
        this.header = header;
        this.listener = listener;
    }

    public void startElection(String reason) {
        long thisRound;
        lock.lock();
        try {
            if (electionInProgress) {
                return;
            }
            electionInProgress = true;
            answered = false;
            thisRound = ++round;
            log.info("iniciando eleicao: {}", reason);
            events.event(clock.tick(), "ELECTION_START", reason);
        } finally {
            lock.unlock();
        }
        if (higher.isEmpty()) {
            scheduler.execute(() -> tryToWin(thisRound));
            return;
        }
        for (int peer : higher) {
            ElectionMsg msg = ElectionMsg.newBuilder().setHeader(header.get()).build();
            peers.call(peer, stub -> stub.election(msg), ElectionReply::getHeader,
                    reply -> {
                        if (reply.getAlive()) {
                            onAnswer(thisRound);
                        }
                    },
                    failure -> { });
        }
        scheduler.schedule(() -> tryToWin(thisRound), ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void onAnswer(long thisRound) {
        lock.lock();
        try {
            if (thisRound != round || !electionInProgress || answered) {
                return;
            }
            answered = true;
        } finally {
            lock.unlock();
        }
        scheduler.schedule(() -> onCoordinatorTimeout(thisRound), COORDINATOR_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void onCoordinatorTimeout(long thisRound) {
        lock.lock();
        try {
            if (thisRound != round || !electionInProgress) {
                return;
            }
            electionInProgress = false;
        } finally {
            lock.unlock();
        }
        startElection("Coordinator nao chegou");
    }

    private void tryToWin(long thisRound) {
        long newEpoch;
        lock.lock();
        try {
            if (thisRound != round || !electionInProgress || answered) {
                return;
            }
            newEpoch = Math.max(epoch, seenEpoch) + 1;
            epoch = newEpoch;
            seenEpoch = newEpoch;
            leaderId = selfId;
            electionInProgress = false;
            log.info("no {} e o lider, epoca {}", selfId, newEpoch);
            events.event(clock.tick(), "LEADER_ELECTED", "lider " + selfId + " epoca " + newEpoch);
        } finally {
            lock.unlock();
        }
        listener.onLeaderChanged(selfId, newEpoch);
        for (int peer : others) {
            sendCoordinator(peer, newEpoch);
        }
    }

    private void sendCoordinator(int peer, long newEpoch) {
        CoordinatorMsg msg = CoordinatorMsg.newBuilder()
                .setHeader(header.get()).setLeaderId(selfId).setNewEpoch(newEpoch).build();
        peers.call(peer, stub -> stub.coordinator(msg), Ack::getHeader,
                ack -> {
                    listener.onCoordinatorAck(ack);
                    checkRejection(ack);
                },
                failure -> { });
    }

    /**
     * Quem recusou por ter época maior nos mostrou que estamos atrasados. É o caso de um nó que reiniciou
     * com época 0: com a época certa já aprendida, ele repete a eleição e passa a ter direito de vencer.
     */
    public void checkRejection(Ack ack) {
        if (!ack.getOk() && ack.getHeader().getEpoch() > epoch()) {
            startElection("epoca defasada");
        }
    }

    public ElectionReply onElection(ElectionMsg msg, Header replyHeader) {
        int sender = msg.getHeader().getSenderId();
        if (sender < selfId) {
            if (isLeader()) {
                // Já somos o líder: basta avisar quem perguntou, sem gastar uma época nova.
                sendCoordinator(sender, epoch());
            } else {
                startElection("Election recebido do no " + sender);
            }
        }
        return ElectionReply.newBuilder().setHeader(replyHeader).setAlive(true).build();
    }

    /** Coordinator ou heartbeat: aceita o líder se a época dele não for antiga. */
    public boolean acceptLeader(int newLeader, long newEpoch) {
        boolean changed;
        lock.lock();
        try {
            // Na mesma época, ganha o maior ID: nós subindo juntos podem anunciar a mesma época.
            if (newEpoch < epoch || (newEpoch == epoch && newLeader < leaderId)) {
                return false;
            }
            changed = newLeader != leaderId || newEpoch != epoch;
            leaderId = newLeader;
            epoch = newEpoch;
            seenEpoch = Math.max(seenEpoch, newEpoch);
            electionInProgress = false;
            round++;
            if (changed) {
                log.info("lider agora e o no {}, epoca {}", newLeader, newEpoch);
                events.event(clock.tick(), "LEADER_ACCEPTED", "lider " + newLeader + " epoca " + newEpoch);
            }
        } finally {
            lock.unlock();
        }
        if (changed) {
            listener.onLeaderChanged(newLeader, newEpoch);
        }
        if (newLeader < selfId) {
            startElection("lider com ID menor que o meu");
        }
        return true;
    }

    /**
     * Fencing: um líder que vê uma época maior que a sua foi substituído (por exemplo, ficou isolado numa
     * partição). Ele deixa de coordenar na hora, antes de mandar mais ordens, e entra numa eleição.
     */
    public void observeEpoch(long remoteEpoch) {
        boolean fenced = false;
        lock.lock();
        try {
            seenEpoch = Math.max(seenEpoch, remoteEpoch);
            if (leaderId == selfId && remoteEpoch > epoch) {
                leaderId = NO_LEADER;
                fenced = true;
                log.warn("epoca {} maior que a minha ({}): deixo de ser lider", remoteEpoch, epoch);
                events.event(clock.tick(), "LEADER_FENCED", "epoca " + epoch + " < " + remoteEpoch);
            }
        } finally {
            lock.unlock();
        }
        if (fenced) {
            listener.onLeaderChanged(NO_LEADER, remoteEpoch);
            startElection("epoca maior vista");
        }
    }

    public int leaderId() {
        lock.lock();
        try {
            return leaderId;
        } finally {
            lock.unlock();
        }
    }

    public long epoch() {
        lock.lock();
        try {
            return epoch;
        } finally {
            lock.unlock();
        }
    }

    public boolean isLeader() {
        return leaderId() == selfId;
    }

    public boolean inProgress() {
        lock.lock();
        try {
            return electionInProgress;
        } finally {
            lock.unlock();
        }
    }
}
