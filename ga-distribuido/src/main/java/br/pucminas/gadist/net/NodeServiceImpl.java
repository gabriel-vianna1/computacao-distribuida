package br.pucminas.gadist.net;

import br.pucminas.gadist.Node;
import br.pucminas.gadist.rpc.Ack;
import br.pucminas.gadist.rpc.CoordinatorMsg;
import br.pucminas.gadist.rpc.ElectionMsg;
import br.pucminas.gadist.rpc.ElectionReply;
import br.pucminas.gadist.rpc.FinalResult;
import br.pucminas.gadist.rpc.HeartbeatMsg;
import br.pucminas.gadist.rpc.MigrateMsg;
import br.pucminas.gadist.rpc.NodeGrpc;
import br.pucminas.gadist.rpc.ProgressMsg;
import br.pucminas.gadist.rpc.StartJobMsg;
import br.pucminas.gadist.rpc.StopJobMsg;
import br.pucminas.gadist.rpc.Header;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.function.Supplier;

/** Lado servidor do gRPC. A lógica fica no {@link Node}; aqui só se liga pedido a resposta. */
public final class NodeServiceImpl extends NodeGrpc.NodeImplBase {

    private final Node node;

    public NodeServiceImpl(Node node) {
        this.node = node;
    }

    /** Uma mensagem descartada pela injeção de falhas some como se a rede a tivesse perdido. */
    private <T> void reply(StreamObserver<T> out, String rpc, Header header, Supplier<T> handler) {
        if (node.faults().dropsIncoming(rpc, header.getSenderId())) {
            out.onError(Status.UNAVAILABLE.withDescription("falha simulada").asRuntimeException());
            return;
        }
        out.onNext(handler.get());
        out.onCompleted();
    }

    @Override
    public void election(ElectionMsg request, StreamObserver<ElectionReply> out) {
        reply(out, "Election", request.getHeader(), () -> node.handleElection(request));
    }

    @Override
    public void coordinator(CoordinatorMsg request, StreamObserver<Ack> out) {
        reply(out, "Coordinator", request.getHeader(), () -> node.handleCoordinator(request));
    }

    @Override
    public void heartbeat(HeartbeatMsg request, StreamObserver<Ack> out) {
        reply(out, "Heartbeat", request.getHeader(), () -> node.handleHeartbeat(request));
    }

    @Override
    public void startJob(StartJobMsg request, StreamObserver<Ack> out) {
        reply(out, "StartJob", request.getHeader(), () -> node.handleStartJob(request));
    }

    @Override
    public void stopJob(StopJobMsg request, StreamObserver<FinalResult> out) {
        reply(out, "StopJob", request.getHeader(), () -> node.handleStopJob(request));
    }

    @Override
    public void migrate(MigrateMsg request, StreamObserver<Ack> out) {
        reply(out, "Migrate", request.getHeader(), () -> node.handleMigrate(request));
    }

    @Override
    public void reportProgress(ProgressMsg request, StreamObserver<Ack> out) {
        reply(out, "ReportProgress", request.getHeader(), () -> node.handleReportProgress(request));
    }
}
