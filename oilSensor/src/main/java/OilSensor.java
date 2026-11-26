import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.stub.StreamObserver;
import weather.grpc.*;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class OilSensor {

    private static final OilDataLoader oilDataLoader = new OilDataLoader();
    private static final boolean IS_ACTIVE = true;
    private static final int DATA_SIZE = 1_000_000;
    private static final int MS_INTERVAL = 1;
    private static final double TRAIN_RATIO = 0.70;
    private static final double TEST_START_RATIO = 0.85;

    public static void main(String[] args) {
        if (!IS_ACTIVE) return;

        try {
            System.out.println("OIL SENSOR STARTED");

            List<OilData> data = oilDataLoader.loadOilData(DATA_SIZE);
            if (data == null || data.size() < 100) throw new IllegalStateException("Insufficient oil data");

            int trainEnd = (int) (data.size() * TRAIN_RATIO);
            int testStart = (int) (data.size() * TEST_START_RATIO);

            double sum = 0;
            for (int i = 0; i < trainEnd; i++) sum += data.get(i).getOilTemperature();
            double globalMean = sum / trainEnd;

            double squaredSum = 0;
            for (int i = 0; i < trainEnd; i++) {
                double difference = data.get(i).getOilTemperature() - globalMean;
                squaredSum += difference * difference;
            }
            double globalSigma = Math.sqrt(squaredSum / (trainEnd - 1));

            System.out.println("[OilSensor] Training observations: " + trainEnd);
            System.out.println("[OilSensor] Validation observations: " + (testStart - trainEnd));
            System.out.println("[OilSensor] Test observations: " + (data.size() - testStart));
            System.out.println("[OilSensor] Training mean: " + globalMean);
            System.out.println("[OilSensor] Training sigma: " + globalSigma);

            sendAllData(data, testStart, globalMean, globalSigma);
        } catch (Exception e) {
            System.err.println("[OilSensor] Error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void sendAllData(List<OilData> data, int testStart, double globalMean, double globalSigma) throws InterruptedException {
        ManagedChannel channel = ManagedChannelBuilder.forAddress("changeDetector", 50051).usePlaintext().build();
        ChangeDetectorServiceGrpc.ChangeDetectorServiceBlockingStub blockingStub = ChangeDetectorServiceGrpc.newBlockingStub(channel)
                .withWaitForReady().withDeadlineAfter(5, TimeUnit.MINUTES);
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

    private static void sendGlobalMean(ChangeDetectorServiceGrpc.ChangeDetectorServiceBlockingStub stub, double globalMean) {
        GlobalMeanResponse response = stub.sendGlobalMean(GlobalMeanRequest.newBuilder().setGlobalMean(globalMean).build());
        System.out.println("[OilSensor] Mean acknowledged: " + response.getReceived());
    }

    private static void sendGlobalSigma(ChangeDetectorServiceGrpc.ChangeDetectorServiceBlockingStub stub, double globalSigma) {
        GlobalSigmaResponse response = stub.sendGlobalSigma(GlobalSigmaRequest.newBuilder().setGlobalSigma(globalSigma).build());
        System.out.println("[OilSensor] Sigma acknowledged: " + response.getReceived());
    }

    private static void sendData(ChangeDetectorServiceGrpc.ChangeDetectorServiceStub stub, List<OilData> data, int testStart) throws InterruptedException {
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();

        StreamObserver<WeatherDataRequest> sender = stub.sendWeatherData(new StreamObserver<>() {
            @Override
            public void onNext(WeatherDataResponse response) {
                System.out.println("[OilSensor] Data acknowledged: " + response.getReceived());
            }

            @Override
            public void onError(Throwable throwable) {
                error.set(throwable);
                System.err.println("[OilSensor] Stream error: " + throwable.getMessage());
                finished.countDown();
            }

            @Override
            public void onCompleted() {
                finished.countDown();
            }
        });

        int totalCount = data.size() - testStart;
        int sentCount = 0;
        long startTime = System.nanoTime();
        long lastProgressLog = startTime;

        System.out.println("[OilSensor] Started streaming " + totalCount + " test observations");

        for (int i = testStart; i < data.size(); i++) {
            if (error.get() != null) throw new IllegalStateException("Stream failed", error.get());

            OilData entry = data.get(i);
            WeatherDataRequest request = WeatherDataRequest.newBuilder()
                    .setTimestamp(entry.getTimestamp().atZone(ZoneOffset.UTC).toEpochSecond())
                    .setTemperature(entry.getOilTemperature())
                    .setSequenceIndex(i)
                    .build();

            sender.onNext(request);
            sentCount++;

            long now = System.nanoTime();
            if (now - lastProgressLog >= TimeUnit.MINUTES.toNanos(1)) {
                System.out.printf(Locale.US, "[OilSensor] Progress: %.1f%% | Sent: %d/%d | Elapsed: %ds%n", 100.0 * sentCount / totalCount, sentCount, totalCount, TimeUnit.NANOSECONDS.toSeconds(now - startTime));
                lastProgressLog = now;
            }

            Thread.sleep(MS_INTERVAL);
        }

        sender.onCompleted();

        if (!finished.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("Stream completion timeout");
        if (error.get() != null) throw new IllegalStateException("Stream failed", error.get());

        System.out.printf(Locale.US, "[OilSensor] Finished: %d/%d (100%%) | Duration: %.1fs%n", sentCount, totalCount, (System.nanoTime() - startTime) / 1_000_000_000.0);
    }
}