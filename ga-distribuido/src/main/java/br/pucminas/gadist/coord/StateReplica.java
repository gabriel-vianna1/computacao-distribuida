package br.pucminas.gadist.coord;

import br.pucminas.gadist.rpc.CoordinatorState;

/**
 * Cópia de backup do estado do coordenador, guardada em todo nó que não é o líder.
 * Só vale a cópia mais nova: maior época e, dentro dela, maior versão.
 */
public final class StateReplica {

    /** Estado recebido e o instante local do recebimento, para corrigir o tempo decorrido do job. */
    public record Copy(CoordinatorState state, long epoch, long receivedAtMs) {
    }

    private Copy latest;

    public synchronized boolean update(CoordinatorState state, long epoch) {
        if (latest != null && (epoch < latest.epoch()
                || (epoch == latest.epoch() && state.getVersion() <= latest.state().getVersion()))) {
            return false;
        }
        latest = new Copy(state, epoch, System.currentTimeMillis());
        return true;
    }

    public synchronized Copy latest() {
        return latest;
    }
}
