
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.stub.StreamObserver;
import lombok.AllArgsConstructor;
import weather.grpc.*;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@AllArgsConstructor
public class WeatherSensor {
    private static final WeatherDataLoader weatherDataLoader = new WeatherDataLoader();
    private final int DATA_SIZE;
    private final int MS_INTERVAL;
    private static final double TRAIN_RATIO = 0.70;
    private static final double TEST_START_RATIO = 0.85;

    public void start() {
        try {
            System.out.println("WEATHER SENSOR STARTED");
            List<WeatherData> data = weatherDataLoader.loadWeatherData(DATA_SIZE);
            if (data == null || data.isEmpty()) throw new IllegalStateException("No weather data loaded");

            int trainEnd = (int) (data.size() * TRAIN_RATIO);
            int testStart = (int) (data.size() * TEST_START_RATIO);
            if (trainEnd < 2 || testStart >= data.size()) throw new IllegalStateException("Insufficient weather data");

            double globalMean = 0;
            for (int i = 0; i < trainEnd; i++) globalMean += data.get(i).getTemperature();
            globalMean /= trainEnd;

            double squaredSum = 0;
            for (int i = 0; i < trainEnd; i++) squaredSum += Math.pow(data.get(i).getTemperature() - globalMean, 2);
            double globalSigma = Math.sqrt(squaredSum / (trainEnd - 1));

            System.out.println("Training observations: " + trainEnd);
            System.out.println("Test observations: " + (data.size() - testStart));
            System.out.println("Global mean calculated: " + globalMean);
            System.out.println("Global sigma calculated: " + globalSigma);

            sendAllData(data, testStart, globalMean, globalSigma);
        } catch (Exception e) {
            System.err.println("[WeatherSensor] Error: " + e.getMessage());
            throw new IllegalStateException("Weather sensor failed", e);
        }
    }

    private void sendAllData(List<WeatherData> data, int testStart, double globalMean, double globalSigma) throws InterruptedException {
        System.out.println("Sending weather data to change detector...");
        ManagedChannel channel = ManagedChannelBuilder.forAddress("changeDetector", 50051).usePlaintext().build();
        ChangeDetectorServiceGrpc.ChangeDetectorServiceBlockingStub blockingStub = ChangeDetectorServiceGrpc.newBlockingStub(channel).withWaitForReady().withDeadlineAfter(5, TimeUnit.MINUTES);
        ChangeDetectorServiceGrpc.ChangeDetectorServiceStub asyncStub = ChangeDetectorServiceGrpc.newStub(channel);

        try {
            sendGlobalMean(blockingStub, globalMean);
            sendGlobalSigma(blockingStub, globalSigma);
            sendData(asyncStub, data, testStart);
        } finally {
            channel.shutdown();
            if (!channel.awaitTermination(10, TimeUnit.SECONDS)) channel.shutdownNow();
        }
    }

    private void sendGlobalMean(ChangeDetectorServiceGrpc.ChangeDetectorServiceBlockingStub stub, double globalMean) {
        GlobalMeanResponse response = stub.sendGlobalMean(GlobalMeanRequest.newBuilder().setGlobalMean(globalMean).build());
        if (!response.getReceived()) throw new IllegalStateException("Global mean not acknowledged");
        System.out.println("Global mean acknowledged: " + response.getReceived());
    }

    private void sendGlobalSigma(ChangeDetectorServiceGrpc.ChangeDetectorServiceBlockingStub stub, double globalSigma) {
        GlobalSigmaResponse response = stub.sendGlobalSigma(GlobalSigmaRequest.newBuilder().setGlobalSigma(globalSigma).build());
        if (!response.getReceived()) throw new IllegalStateException("Global sigma not acknowledged");
        System.out.println("Global sigma acknowledged: " + response.getReceived());
    }

    private void sendData(ChangeDetectorServiceGrpc.ChangeDetectorServiceStub stub, List<WeatherData> data, int testStart) throws InterruptedException {
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();

        StreamObserver<WeatherDataRequest> sender = stub.sendWeatherData(new StreamObserver<>() {
            @Override
            public void onNext(WeatherDataResponse response) {
                System.out.println("Weather data acknowledged: " + response.getReceived());
            }

            @Override
            public void onError(Throwable throwable) {
                error.set(throwable);
                System.err.println("[WeatherSensor] Stream error: " + throwable.getMessage());
                finished.countDown();
            }

            @Override
            public void onCompleted() {
                System.out.println("Server closed stream");
                finished.countDown();
            }
        });

        int totalCount = data.size() - testStart;
        long startTime = System.nanoTime();
        long lastProgressLog = startTime;
        System.out.println("[WeatherSensor] Started streaming " + totalCount + " observations");

        for (int i = testStart; i < data.size(); i++) {
            if (error.get() != null) throw new IllegalStateException("Stream failed", error.get());

            WeatherData entry = data.get(i);
            WeatherDataRequest request = WeatherDataRequest.newBuilder()
                    .setTimestamp(entry.getTimestamp().atZone(ZoneOffset.UTC).toEpochSecond())
                    .setTemperature(entry.getTemperature())
                    .setSequenceIndex(i)
                    .build();

            sender.onNext(request);

            long now = System.nanoTime();
            int sentCount = i - testStart + 1;
            if (now - lastProgressLog >= TimeUnit.MINUTES.toNanos(1)) {
                System.out.printf(Locale.US, "[WeatherSensor] Progress: %.1f%% | Sent: %d/%d | Elapsed: %ds%n", 100.0 * sentCount / totalCount, sentCount, totalCount, TimeUnit.NANOSECONDS.toSeconds(now - startTime));
                lastProgressLog = now;
            }

            Thread.sleep(MS_INTERVAL);
        }

        sender.onCompleted();
        if (!finished.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("Stream completion timeout");
        if (error.get() != null) throw new IllegalStateException("Stream failed", error.get());

        System.out.printf(Locale.US, "[WeatherSensor] Finished: %d/%d (100%%) | Duration: %.1fs%n", totalCount, totalCount, (System.nanoTime() - startTime) / 1_000_000_000.0);
    }
}
