package br.pucminas.gadist.net;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Falhas de rede simuladas, para testar partição e perda de mensagens sem mexer no firewall.
 * Uma partição precisa ser declarada nos dois lados para bloquear também as respostas.
 */
public final class FaultInjection {

    private final Set<Integer> partitioned = ConcurrentHashMap.newKeySet();
    private final Set<String> droppedIncoming = ConcurrentHashMap.newKeySet();

    /** Corta a comunicação com estes nós, nos dois sentidos, a partir deste nó. */
    public void partition(int... peers) {
        for (int p : peers) {
            partitioned.add(p);
        }
    }

    /** Descarta toda chamada recebida deste RPC (ex.: "StopJob"), como se a mensagem tivesse se perdido. */
    public void dropIncoming(String rpc) {
        droppedIncoming.add(rpc);
    }

    public void heal() {
        partitioned.clear();
        droppedIncoming.clear();
    }

    public boolean isPartitioned(int peer) {
        return partitioned.contains(peer);
    }

    public boolean dropsIncoming(String rpc, int sender) {
        return partitioned.contains(sender) || droppedIncoming.contains(rpc);
    }
}
