package common;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.stub.StreamObserver;
import weather.grpc.Empty;
import weather.grpc.ReceiverServiceGrpc;
import weather.grpc.WeatherDataRequest;
import weather.grpc.WeatherDataResponse;

import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;

public class ReceiverClient {
    private final ManagedChannel channel;
    private final ReceiverServiceGrpc.ReceiverServiceStub stub;
    private final ReceiverServiceGrpc.ReceiverServiceBlockingStub blockingStub;
    private StreamObserver<WeatherDataRequest> requestObserver;

    public ReceiverClient(String host, int port) {
        channel = ManagedChannelBuilder.forAddress(host, port).usePlaintext().build();
        stub = ReceiverServiceGrpc.newStub(channel);
        blockingStub = ReceiverServiceGrpc.newBlockingStub(channel);

        try {
            System.out.println("[ChangeDetector] Waiting for receiver...");
            blockingStub.withWaitForReady().withDeadlineAfter(5, TimeUnit.MINUTES).getUtilization(Empty.getDefaultInstance());
            System.out.println("[ChangeDetector] Receiver ready.");
            openStream();
        } catch (RuntimeException e) {
            channel.shutdownNow();
            throw new IllegalStateException("Receiver not available", e);
        }
    }

    private void openStream() {
        requestObserver = stub.sendWeatherData(new StreamObserver<>() {
            @Override
            public void onNext(WeatherDataResponse response) {}

            @Override
            public void onError(Throwable throwable) {
                System.err.println("[ChangeDetector] Receiver stream error: " + throwable.getMessage());
            }

            @Override
            public void onCompleted() {}
        });
    }

    public void send(SensorData data) {
        requestObserver.onNext(WeatherDataRequest.newBuilder()
                .setTimestamp(data.getTimestamp().atZone(ZoneOffset.UTC).toEpochSecond())
                .setTemperature(data.getValue())
                .setSequenceIndex(data.getSequenceIndex())
                .build());
    }

    public void sendForecastTick(long sequenceIndex) {
        requestObserver.onNext(WeatherDataRequest.newBuilder().setSequenceIndex(sequenceIndex).setForecastTick(true).build());
    }

    public double getReceiverUtilization() {
        return blockingStub.getUtilization(Empty.getDefaultInstance()).getUtilization();
    }

    public void close() {
        requestObserver.onCompleted();
        channel.shutdown();
    }
}