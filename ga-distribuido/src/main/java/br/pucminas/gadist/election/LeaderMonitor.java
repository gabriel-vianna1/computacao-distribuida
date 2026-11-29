package br.pucminas.gadist.election;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Envia heartbeats quando este nó é o líder e, nos outros casos, vigia o silêncio do líder. */
public final class LeaderMonitor {

    private static final Logger log = LoggerFactory.getLogger(LeaderMonitor.class);
    private static final long HEARTBEAT_INTERVAL_MS = 1000;
    private static final long CHECK_INTERVAL_MS = 250;
    private static final long LEADER_TIMEOUT_MS = 3000;

    private final BullyElection election;
    private final Runnable sendHeartbeats;
    private volatile long lastHeartbeatMs = System.currentTimeMillis();

    public LeaderMonitor(BullyElection election, Runnable sendHeartbeats) {
        this.election = election;
        this.sendHeartbeats = sendHeartbeats;
    }

    public void start(ScheduledExecutorService scheduler) {
        scheduler.scheduleAtFixedRate(guarded(this::beat), 0, HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);
        scheduler.scheduleAtFixedRate(guarded(this::check), CHECK_INTERVAL_MS, CHECK_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    public void onHeartbeat() {
        lastHeartbeatMs = System.currentTimeMillis();
    }

    private void beat() {
        if (election.isLeader()) {
            sendHeartbeats.run();
        }
    }

    private void check() {
        if (election.isLeader() || election.inProgress()) {
            lastHeartbeatMs = System.currentTimeMillis();
        } else if (System.currentTimeMillis() - lastHeartbeatMs > LEADER_TIMEOUT_MS) {
            lastHeartbeatMs = System.currentTimeMillis();
            election.startElection("lider sem heartbeat por 3 s");
        }
    }

    /** Uma exceção não tratada cancelaria silenciosamente a tarefa periódica. */
    private static Runnable guarded(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.error("erro em tarefa periodica", e);
            }
        };
    }
}
