import smile.data.DataFrame;
import smile.data.formula.Formula;
import smile.regression.LinearModel;
import smile.regression.RidgeRegression;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class ForecastModel {
    private final LinearModel model;
    private final int windowSize;
    private final int horizon;

    private ForecastModel(LinearModel model, int windowSize, int horizon) {
        this.model = model;
        this.windowSize = windowSize;
        this.horizon = horizon;
    }

    public static ForecastModel train(Path trainingFile, int windowSize, int horizon, double lambda) throws IOException {
        List<String> lines = Files.readAllLines(trainingFile);
        if (lines.size() < windowSize + horizon + 2) throw new IllegalArgumentException("Insufficient training data");

        double[] values = new double[lines.size() - 1];
        for (int i = 1; i < lines.size(); i++) {
            values[i - 1] = Double.parseDouble(lines.get(i).trim());
            if (!Double.isFinite(values[i - 1])) throw new IllegalArgumentException("Invalid training value at line " + (i + 1));
        }

        int samples = values.length - windowSize - horizon + 1;
        double[][] rows = new double[samples][windowSize + 1];

        for (int i = 0; i < samples; i++) {
            System.arraycopy(values, i, rows[i], 0, windowSize);
            rows[i][windowSize] = values[i + windowSize - 1 + horizon];
        }

        String[] columns = new String[windowSize + 1];
        for (int i = 0; i < windowSize; i++) columns[i] = "lag_" + i;
        columns[windowSize] = "target";

        DataFrame dataframe = DataFrame.of(rows, columns);
        LinearModel model = RidgeRegression.fit(Formula.lhs("target"), dataframe, lambda);
        return new ForecastModel(model, windowSize, horizon);
    }

    public double predict(double[] window) {
        if (window == null || window.length != windowSize) throw new IllegalArgumentException("Invalid forecast window");
        return model.predict(window);
    }

    public int getHorizon() {
        return horizon;
    }
}