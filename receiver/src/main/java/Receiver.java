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
import java.util.Arrays;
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
    private static final BlockingQueue<SensorObservation> queue = new LinkedBlockingQueue<>();
    private static final Path QUEUE_LOG = Path.of("/app/results/receiver_queue.csv");
    private static final Path FORECAST_LOG = Path.of("/app/results/receiver_forecasts.csv");
    private static final Path TRAINING_FILE = Path.of(System.getenv().getOrDefault("TRAINING_FILE", "/app/training/oil_train.csv"));

    private static final long MIN_PROCESSING_MS = 2;
    private static final long MAX_PROCESSING_MS = 40;
    private static final long IDLE_TIMEOUT_SECONDS = 30;

    private static final int FORECAST_WINDOW_SIZE = 100;
    private static final int FORECAST_HORIZON = 1;
    private static final double RIDGE_LAMBDA = 1.0;

    private static final AtomicLong lastReceived = new AtomicLong(System.nanoTime());
    private static final AtomicLong receivedCount = new AtomicLong();
    private static final AtomicLong processedCount = new AtomicLong();
    private static final AtomicLong receivedInterval = new AtomicLong();
    private static final AtomicLong processedInterval = new AtomicLong();
    private static final AtomicLong forecastTickCount = new AtomicLong();
    private static final AtomicLong validForecastWindowCount = new AtomicLong();
    private static final AtomicInteger activeStreams = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        System.out.println("[Receiver] Training Smile Ridge Regression...");
        ForecastModel forecastModel = ForecastModel.train(TRAINING_FILE, FORECAST_WINDOW_SIZE, FORECAST_HORIZON, RIDGE_LAMBDA);
        System.out.println("[Receiver] Smile training completed.");

        LoadGenerator loadGenerator = new LoadGenerator();
        TimeSeriesBuffer timeSeriesBuffer = new TimeSeriesBuffer(512);
        ForecastLogger forecastLogger = new ForecastLogger(FORECAST_LOG);
        long startTime = System.nanoTime();

        Thread processingThread = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    SensorObservation observation = queue.take();
                    double utilization = Math.max(0.0, Math.min(1.0, loadGenerator.getUtilization()));

                    long processingTimeMs = Math.round(MIN_PROCESSING_MS + (MAX_PROCESSING_MS - MIN_PROCESSING_MS) * utilization);
                    Thread.sleep(processingTimeMs);

                    timeSeriesBuffer.addObservation(observation);
                    processedCount.incrementAndGet();
                    processedInterval.incrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "receiver-processor");

        processingThread.start();

        Files.createDirectories(QUEUE_LOG.getParent());
        BufferedWriter writer = Files.newBufferedWriter(QUEUE_LOG);
        writer.write("elapsed_ms,queue_size,cpu_utilization,received_per_second,processed_per_second");
        writer.newLine();
        writer.flush();

        ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();
        AtomicBoolean loggingEnabled = new AtomicBoolean(true);
        long[] lastSampleTime = {startTime};

        Server server = ServerBuilder.forPort(50051)
                .addService(new ReceiverServiceImpl(loadGenerator, timeSeriesBuffer, forecastModel, forecastLogger))
                .build()
                .start();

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
                writer.write(String.format(Locale.US, "%d,%d,%.4f,%.2f,%.2f%n", elapsedMs, queueSize, utilization, arrivalRate, processingRate));
                writer.flush();
            } catch (IOException e) {
                loggingEnabled.set(false);
                System.err.println("[Receiver] CSV logging failed: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.SECONDS);

        monitor.scheduleAtFixedRate(() -> {
            long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startTime);

            System.out.println("[Receiver] Time: " + seconds
                    + "s | Received: " + receivedCount.get()
                    + " | Processed: " + processedCount.get()
                    + " | Queue: " + queue.size()
                    + " | Forecast ticks: " + forecastTickCount.get()
                    + " | Valid forecast windows: " + validForecastWindowCount.get()
                    + " | Active streams: " + activeStreams.get()
                    + " | Utilization: " + loadGenerator.getUtilization());
        }, 10, 10, TimeUnit.SECONDS);

        monitor.scheduleAtFixedRate(() -> {
            long idleSeconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - lastReceived.get());

            if ((receivedCount.get() > 0 || forecastTickCount.get() > 0)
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

        monitor.shutdown();
        if (!monitor.awaitTermination(2, TimeUnit.SECONDS)) monitor.shutdownNow();

        processingThread.interrupt();
        processingThread.join(2000);

        writer.close();
        forecastLogger.close();

        System.out.println("[Receiver] Final received: " + receivedCount.get()
                + " | Processed: " + processedCount.get()
                + " | Forecast ticks: " + forecastTickCount.get()
                + " | Valid forecast windows: " + validForecastWindowCount.get());
    }

    static class ReceiverServiceImpl extends ReceiverServiceGrpc.ReceiverServiceImplBase {
        private final LoadGenerator loadGenerator;
        private final TimeSeriesBuffer timeSeriesBuffer;
        private final ForecastModel forecastModel;
        private final ForecastLogger forecastLogger;

        ReceiverServiceImpl(LoadGenerator loadGenerator, TimeSeriesBuffer timeSeriesBuffer, ForecastModel forecastModel, ForecastLogger forecastLogger) {
            this.loadGenerator = loadGenerator;
            this.timeSeriesBuffer = timeSeriesBuffer;
            this.forecastModel = forecastModel;
            this.forecastLogger = forecastLogger;
        }

        @Override
        public StreamObserver<WeatherDataRequest> sendWeatherData(StreamObserver<WeatherDataResponse> responseObserver) {
            activeStreams.incrementAndGet();
            AtomicBoolean streamClosed = new AtomicBoolean(false);

            return new StreamObserver<>() {
                private void closeStream() {
                    if (streamClosed.compareAndSet(false, true)) activeStreams.decrementAndGet();
                }

                @Override
                public void onNext(WeatherDataRequest request) {
                    long now = System.nanoTime();
                    lastReceived.set(now);

                    if (request.getForecastTick()) {
                        long forecastIndex = request.getSequenceIndex();
                        long tickNumber = forecastTickCount.incrementAndGet();
                        TimeSeriesBuffer.ForecastSnapshot snapshot = timeSeriesBuffer.snapshot(forecastIndex, FORECAST_WINDOW_SIZE);
                        double[] window = snapshot.window();
                        long latestProcessedIndex = snapshot.latestProcessedIndex();
                        int queueSize = queue.size();

                        double prediction = Double.NaN;
                        double naivePrediction = Double.NaN;
                        long inferenceNs = 0;
                        boolean valid = window != null;

                        if (valid) {
                            validForecastWindowCount.incrementAndGet();
                            naivePrediction = window[window.length - 1];
                            long inferenceStart = System.nanoTime();
                            prediction = forecastModel.predict(window);
                            inferenceNs = System.nanoTime() - inferenceStart;
                        }

                        try {
                            forecastLogger.write(forecastIndex, FORECAST_HORIZON, latestProcessedIndex, queueSize, prediction, naivePrediction, inferenceNs, valid);
                        } catch (IOException e) {
                            throw new IllegalStateException("Failed to write forecast CSV", e);
                        }

                        if (tickNumber <= 10 || tickNumber % 100 == 0) {
                            System.out.println("[Forecast] Index: " + forecastIndex
                                    + " | Latest processed index: " + latestProcessedIndex
                                    + " | Data age: " + (latestProcessedIndex < 0 ? "N/A" : forecastIndex - latestProcessedIndex)
                                    + " | Queue: " + queueSize
                                    + " | Prediction: " + prediction
                                    + " | Naive: " + naivePrediction
                                    + " | Window: " + Arrays.toString(window));
                        }
                        return;
                    }

                    SensorObservation observation = new SensorObservation(request.getSequenceIndex(), request.getTimestamp(), request.getTemperature(), now);
                    queue.add(observation);
                    receivedCount.incrementAndGet();
                    receivedInterval.incrementAndGet();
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
                    responseObserver.onNext(WeatherDataResponse.newBuilder().setReceived(true).build());
                    responseObserver.onCompleted();
                }
            };
        }

        @Override
        public void getUtilization(Empty request, StreamObserver<UtilizationResponse> responseObserver) {
            double utilization = loadGenerator.getUtilization();
            responseObserver.onNext(UtilizationResponse.newBuilder().setUtilization(utilization).build());
            responseObserver.onCompleted();
        }
    }
}