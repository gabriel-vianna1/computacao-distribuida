package br.pucminas.gadist.clock;

import java.util.concurrent.atomic.AtomicLong;

public final class LamportClock {

    private final AtomicLong lamport;

    public LamportClock() {
        this(0);
    }

    /** Parte de um valor salvo, para o relógio não andar para trás quando o nó reinicia. */
    public LamportClock(long initial) {
        this.lamport = new AtomicLong(initial);
    }

    /** Evento local ou envio de mensagem. */
    public long tick() {
        return lamport.incrementAndGet();
    }

    public long receive(long remote) {
        return lamport.updateAndGet(local -> Math.max(local, remote) + 1);
    }

    public long current() {
        return lamport.get();
    }
}
