
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import weather.grpc.Empty;
import weather.grpc.ReceiverServiceGrpc;
import weather.grpc.WeatherDataRequest;
import weather.grpc.WeatherDataResponse;
import weather.grpc.UtilizationResponse;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class Receiver {

    private static final BlockingQueue<Double> queue = new LinkedBlockingQueue<>();
    private static final Path QUEUE_LOG = Path.of("/app/results/receiver_queue.csv");

    private static final long MIN_PROCESSING_MS = 2;
    private static final long MAX_PROCESSING_MS = 20;
    private static final long IDLE_TIMEOUT_SECONDS = 60;

    private static final AtomicLong lastReceived = new AtomicLong(System.nanoTime());
    private static final AtomicLong receivedCount = new AtomicLong();
    private static final AtomicLong processedCount = new AtomicLong();
    private static final AtomicLong receivedInterval = new AtomicLong();
    private static final AtomicLong processedInterval = new AtomicLong();
    private static final AtomicInteger activeStreams = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        LoadGenerator loadGenerator = new LoadGenerator();
        long startTime = System.nanoTime();

        // Process observations sequentially.
        Thread processingThread = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    queue.take();

                    double utilization = loadGenerator.getUtilization();
                    utilization = Math.max(0.0, Math.min(1.0, utilization));

                    long processingTimeMs = Math.round(
                            MIN_PROCESSING_MS + (MAX_PROCESSING_MS - MIN_PROCESSING_MS) * utilization
                    );

                    Thread.sleep(processingTimeMs);
                    processedCount.incrementAndGet();
                    processedInterval.incrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "receiver-processor");

        processingThread.start();

        // Initialize CSV.
        Files.createDirectories(QUEUE_LOG.getParent());
        BufferedWriter writer = Files.newBufferedWriter(QUEUE_LOG);
        writer.write("elapsed_ms,queue_size,cpu_utilization,received_per_second,processed_per_second");
        writer.newLine();
        writer.flush();

        ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();
        AtomicBoolean loggingEnabled = new AtomicBoolean(true);
        long[] lastSampleTime = {startTime};

        Server server = ServerBuilder.forPort(50051)
                .addService(new ReceiverServiceImpl(loadGenerator))
                .build()
                .start();

        // Record benchmark measurements every second.
        monitor.scheduleAtFixedRate(() -> {
            long now = System.nanoTime();
            double intervalSeconds = (now - lastSampleTime[0]) / 1_000_000_000.0;
            lastSampleTime[0] = now;

            long received = receivedInterval.getAndSet(0);
            long processed = processedInterval.getAndSet(0);

            if (!loggingEnabled.get()) return;

            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(now - startTime);
            int queueSize = queue.size();
            double utilization = loadGenerator.getUtilization();
            double arrivalRate = received / intervalSeconds;
            double processingRate = processed / intervalSeconds;

            try {
                writer.write(String.format(Locale.US, "%d,%d,%.4f,%.2f,%.2f%n",
                        elapsedMs, queueSize, utilization, arrivalRate, processingRate));
                writer.flush();
            } catch (IOException e) {
                loggingEnabled.set(false);
                System.err.println("[Receiver] CSV logging failed: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.SECONDS);

        // Console status every 10 seconds.
        monitor.scheduleAtFixedRate(() -> {
            long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startTime);

            System.out.println("[Receiver] Time: " + seconds
                    + "s | Received: " + receivedCount.get()
                    + " | Processed: " + processedCount.get()
                    + " | Queue: " + queue.size()
                    + " | Active streams: " + activeStreams.get()
                    + " | Utilization: " + loadGenerator.getUtilization());
        }, 10, 10, TimeUnit.SECONDS);

        // Shutdown after stream completion, idle timeout and queue processing.
        monitor.scheduleAtFixedRate(() -> {
            long idleSeconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - lastReceived.get());

            if (receivedCount.get() > 0
                    && idleSeconds >= IDLE_TIMEOUT_SECONDS
                    && activeStreams.get() == 0
                    && queue.isEmpty()
                    && receivedCount.get() == processedCount.get()) {

                System.out.println("[Receiver] Experiment completed. Shutting down.");
                server.shutdown();
            }
        }, 1, 1, TimeUnit.SECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(server::shutdownNow));

        System.out.println("Receiver started on port 50051");
        server.awaitTermination();

        // Cleanup.
        monitor.shutdown();
        if (!monitor.awaitTermination(2, TimeUnit.SECONDS)) monitor.shutdownNow();

        processingThread.interrupt();
        processingThread.join(2000);

        try {
            writer.close();
        } catch (IOException e) {
            System.err.println("[Receiver] Failed to close CSV: " + e.getMessage());
        }

        System.out.println("[Receiver] Final received: " + receivedCount.get()
                + " | Processed: " + processedCount.get());
    }

    static class ReceiverServiceImpl extends ReceiverServiceGrpc.ReceiverServiceImplBase {

        private final LoadGenerator loadGenerator;

        ReceiverServiceImpl(LoadGenerator loadGenerator) {
            this.loadGenerator = loadGenerator;
        }

        @Override
        public StreamObserver<WeatherDataRequest> sendWeatherData(
                StreamObserver<WeatherDataResponse> responseObserver) {

            activeStreams.incrementAndGet();
            AtomicBoolean streamClosed = new AtomicBoolean(false);

            return new StreamObserver<>() {

                private void closeStream() {
                    if (streamClosed.compareAndSet(false, true)) {
                        activeStreams.decrementAndGet();
                    }
                }

                @Override
                public void onNext(WeatherDataRequest request) {
                    queue.add(request.getTemperature());
                    receivedCount.incrementAndGet();
                    receivedInterval.incrementAndGet();
                    lastReceived.set(System.nanoTime());
                }

                @Override
                public void onError(Throwable throwable) {
                    closeStream();

                    if (Status.fromThrowable(throwable).getCode() != Status.Code.CANCELLED) {
                        System.err.println("[Receiver] Stream error: " + throwable.getMessage());
                    }
                }

                @Override
                public void onCompleted() {
                    closeStream();
                    responseObserver.onNext(
                            WeatherDataResponse.newBuilder().setReceived(true).build()
                    );
                    responseObserver.onCompleted();
                }
            };
        }

        @Override
        public void getUtilization(
                Empty request, StreamObserver<UtilizationResponse> responseObserver) {

            double utilization = loadGenerator.getUtilization();
            responseObserver.onNext(
                    UtilizationResponse.newBuilder().setUtilization(utilization).build()
            );
            responseObserver.onCompleted();
        }
    }
}
