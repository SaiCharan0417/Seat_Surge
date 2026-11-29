package com.seatsurge.bot;

import com.seatsurge.bot.SyntheticData.Sample;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Logistic-regression bot classifier, trained from scratch on startup (about 100 ms, no ML library).
 * Chosen because it is EXPLAINABLE: each feature's contribution to the risk score is just
 * weight x standardised value, so every decision can print the exact reasons behind it.
 */
public final class BotModel {
    public record Metrics(double precision, double recall, double f1, double accuracy, int trainSize, int testSize) {}

    public record Trained(BotModel model, Metrics metrics) {}

    public record Contribution(int feature, double value) {}

    private final double[] mean;
    private final double[] std;
    private final double[] w;
    private final double bias;

    private BotModel(double[] mean, double[] std, double[] w, double bias) {
        this.mean = mean;
        this.std = std;
        this.w = w;
        this.bias = bias;
    }

    /** Train on 6,000 synthetic sessions (80/20 split) and measure precision, recall and F1 on the held-out 20%. */
    public static Trained trainDefault() {
        List<Sample> all = new ArrayList<>(SyntheticData.generate(6000, 42));
        Collections.shuffle(all, new Random(7));
        int cut = (int) (all.size() * 0.8);
        List<Sample> train = all.subList(0, cut);
        List<Sample> test = all.subList(cut, all.size());
        BotModel m = train(train, 600, 0.8, 0.0005);
        return new Trained(m, evaluate(m, train.size(), test, 0.5));
    }

    public static BotModel train(List<Sample> data, int epochs, double lr, double l2) {
        int n = data.size();
        int d = BotFeatures.SIZE;
        double[][] x = new double[n][];
        for (int i = 0; i < n; i++) x[i] = data.get(i).features().vector();

        double[] mean = new double[d];
        double[] std = new double[d];
        for (int j = 0; j < d; j++) {
            for (int i = 0; i < n; i++) mean[j] += x[i][j];
            mean[j] /= n;
            for (int i = 0; i < n; i++) std[j] += (x[i][j] - mean[j]) * (x[i][j] - mean[j]);
            std[j] = Math.sqrt(std[j] / n);
            if (std[j] < 1e-9) std[j] = 1;
        }
        for (int i = 0; i < n; i++) for (int j = 0; j < d; j++) x[i][j] = (x[i][j] - mean[j]) / std[j];

        double[] w = new double[d];
        double b = 0;
        for (int e = 0; e < epochs; e++) {
            double[] gw = new double[d];
            double gb = 0;
            for (int i = 0; i < n; i++) {
                double z = b;
                for (int j = 0; j < d; j++) z += w[j] * x[i][j];
                double err = sigmoid(z) - data.get(i).label();
                for (int j = 0; j < d; j++) gw[j] += err * x[i][j];
                gb += err;
            }
            for (int j = 0; j < d; j++) w[j] -= lr * (gw[j] / n + l2 * w[j]);
            b -= lr * gb / n;
        }
        return new BotModel(mean, std, w, b);
    }

    public static Metrics evaluate(BotModel m, int trainSize, List<Sample> test, double threshold) {
        int tp = 0, fp = 0, fn = 0, tn = 0;
        for (Sample s : test) {
            boolean pred = m.score(s.features()) >= threshold;
            boolean actual = s.label() == 1;
            if (pred && actual) tp++;
            else if (pred) fp++;
            else if (actual) fn++;
            else tn++;
        }
        double precision = tp + fp == 0 ? 0 : (double) tp / (tp + fp);
        double recall = tp + fn == 0 ? 0 : (double) tp / (tp + fn);
        double f1 = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
        double acc = (double) (tp + tn) / test.size();
        return new Metrics(round(precision), round(recall), round(f1), round(acc), trainSize, test.size());
    }

    /** Probability (0..1) that the session is a bot. */
    public double score(BotFeatures f) {
        double[] v = f.vector();
        double z = bias;
        for (int j = 0; j < v.length; j++) z += w[j] * (v[j] - mean[j]) / std[j];
        return sigmoid(z);
    }

    /** How much each feature pushed the score up (positive = more bot-like), largest push first. */
    public List<Contribution> explain(BotFeatures f) {
        double[] v = f.vector();
        List<Contribution> out = new ArrayList<>();
        for (int j = 0; j < v.length; j++) out.add(new Contribution(j, w[j] * (v[j] - mean[j]) / std[j]));
        out.sort((a, b) -> Double.compare(b.value(), a.value()));
        return out;
    }

    /** Human-readable reason, built from the strongest contributions. */
    public String reason(BotFeatures f, Action action) {
        List<Contribution> c = explain(f);
        StringBuilder sb = new StringBuilder();
        if (action == Action.ALLOW) {
            // most protective features (largest negative contributions) explain why the session looks human
            for (int i = c.size() - 1, k = 0; i >= 0 && k < 2; i--) {
                if (c.get(i).value() < -0.2) {
                    if (k++ > 0) sb.append("; ");
                    sb.append(f.describe(c.get(i).feature()));
                }
            }
            return sb.length() == 0 ? "No risky signals" : "Looks human: " + sb;
        }
        int k = 0;
        for (Contribution x : c) {
            if (x.value() < 0.3 || k >= 3) break;
            if (k++ > 0) sb.append("; ");
            sb.append(f.describe(x.feature())).append(String.format(" (+%.1f)", x.value()));
        }
        return sb.length() == 0 ? "Combination of weak signals" : sb.toString();
    }

    public Decision decide(BotFeatures f) {
        double p = score(f);
        Action a = Action.fromScore(p);
        return new Decision(a, round(p), reason(f, a), "model");
    }

    private static double sigmoid(double z) {
        if (z > 35) return 1;
        if (z < -35) return 0;
        return 1 / (1 + Math.exp(-z));
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
