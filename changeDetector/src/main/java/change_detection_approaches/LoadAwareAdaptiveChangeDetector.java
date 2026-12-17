package change_detection_approaches;

import common.SensorData;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class LoadAwareAdaptiveChangeDetector extends ChangeDetector {

    private double positiveCusum = 0;
    private double negativeCusum = 0;
    private final double alpha = 0.01;
    private double runningMean;

    private volatile double utilization;
    private final double targetUtilization = 0.5;

    private final ScheduledExecutorService utilizationScheduler = Executors.newSingleThreadScheduledExecutor();

    public LoadAwareAdaptiveChangeDetector() {
        utilizationScheduler.scheduleAtFixedRate(() -> utilization = receiverClient.getReceiverUtilization(), 0, 1, TimeUnit.SECONDS);
    }


    @Override
    protected void stopBackgroundTasks() {
        utilizationScheduler.shutdownNow();
    }

    @Override
    public void setGlobalMean(double globalMean){
        this.globalMean = globalMean;
        this.runningMean = globalMean;
    }

    /**
     * adapts the K parameter dynamically based on the utilization
     * 0.5 to 2 of the original parameter
     */
    @Override
    public double getK() {
        return super.getK() * Math.pow(2, 2 * (utilization - targetUtilization));
    }

    @Override
    public double getH() {
        return super.getH() * Math.pow(2, 2 * (utilization - targetUtilization));
    }

    @Override
    public void sendSensorData(SensorData data) {
        long startTime = System.nanoTime();
        resetInactivityTimer();

        double value = data.getValue();
        double deviation = value - runningMean;
        double K = getK();
        double H = getH();

        positiveCusum = Math.max(0, positiveCusum + deviation - K);
        negativeCusum = Math.max(0, negativeCusum - deviation - K);

        boolean changeDetected = positiveCusum > H || negativeCusum > H;


        //String changeStatus = changeDetected ? "<--- Change Detected" : "";
        //System.out.printf("Utilization = %f; Value = %f; Mean = %f; Deviation = %f; K = %f; H = %f; %s%n", utilization, value, runningMean, deviation, K, H, changeStatus);

        if (changeDetected) {
            receiverClient.send(data);
            positiveCusum = 0;
            negativeCusum = 0;
            runningMean = value;
        } else {
            this.runningMean = (1 - alpha) * runningMean + alpha * data.getValue();
        }

        long latency = System.nanoTime() - startTime;
        benchmark.storeData(data, changeDetected, latency);
    }
}