package io.pulseboard.probe;

import io.grpc.Grpc;
import io.grpc.Server;
import io.grpc.ServerCredentials;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.context.SmartLifecycle;

public class GrpcServerLifecycle implements SmartLifecycle {

    private final int configuredPort;
    private final ProbeService service;
    private final ServerCredentials credentials;
    private volatile Server server;

    public GrpcServerLifecycle(int port, ProbeService service, ServerCredentials credentials) {
        this.configuredPort = port;
        this.service = service;
        this.credentials = credentials;
    }

    @Override
    public void start() {
        try {
            server = Grpc.newServerBuilderForPort(configuredPort, credentials).addService(service).build().start();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot start gRPC server on port " + configuredPort, e);
        }
        // Non-daemon thread keeps the (web-less) JVM alive until shutdown.
        Thread t = new Thread(() -> {
            try { server.awaitTermination(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }, "grpc-await");
        t.setDaemon(false);
        t.start();
    }

    @Override
    public void stop() {
        Server s = server;
        if (s == null) return;
        s.shutdown();
        try {
            if (!s.awaitTermination(5, TimeUnit.SECONDS)) s.shutdownNow();
        } catch (InterruptedException e) {
            s.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        Server s = server;
        return s != null && !s.isShutdown();
    }

    public int port() { return server.getPort(); }
}
