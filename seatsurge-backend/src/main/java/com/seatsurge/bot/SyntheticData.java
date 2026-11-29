package com.seatsurge.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Generates labelled synthetic browsing sessions (label 1 = bot, 0 = human) for training.
 *
 * It is deliberately not trivial: 35% of bots imitate humans (slower, fake pointer activity),
 * 6% of humans sit behind a shared campus/office IP, 8% of humans have not sent telemetry yet,
 * keyboard-only users have no pointer movement, and 3% of labels are flipped as noise.
 * Because the data is synthetic, the reported F1 shows the pipeline works, not how it would
 * score on real traffic.
 */
public final class SyntheticData {
    public record Sample(BotFeatures features, int label) {}

    private SyntheticData() {}

    public static List<Sample> generate(int n, long seed) {
        Random r = new Random(seed);
        List<Sample> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            boolean bot = r.nextDouble() < 0.40;
            BotFeatures f = bot ? bot(r) : human(r);
            int label = bot ? 1 : 0;
            if (r.nextDouble() < 0.03) label = 1 - label; // label noise
            out.add(new Sample(f, label));
        }
        return out;
    }

    static BotFeatures human(Random r) {
        double writes = clip(Math.abs(gauss(r, 4, 3)), 0, 25);
        boolean tel = r.nextDouble() < 0.92;
        double mean = Math.exp(gauss(r, Math.log(2200), 0.5));
        double min = clip(gauss(r, 500, 250), 100, Math.max(100, mean));
        double input = r.nextDouble() < 0.12 ? clip(gauss(r, 20, 8), 3, 60) : clip(gauss(r, 90, 45), 3, 400); // keyboard-only vs pointer users
        double age = r.nextDouble() < 0.25 ? -Math.log(1 - r.nextDouble()) * 21600 : clip(gauss(r, 90, 60), 8, 600);
        double ip = 1 + poisson(r, 0.3);
        if (r.nextDouble() < 0.06) ip = 5 + (-Math.log(1 - r.nextDouble()) * 15); // shared NAT
        return new BotFeatures(writes, mean, min, input, age, Math.min(50, ip), tel);
    }

    static BotFeatures bot(Random r) {
        if (r.nextDouble() < 0.65) { // classic script
            double writes = clip(gauss(r, 120, 50), 20, 600);
            boolean tel = r.nextDouble() < 0.25;
            double mean = Math.exp(gauss(r, Math.log(150), 0.6));
            double min = clip(gauss(r, 25, 15), 2, Math.max(2, mean));
            double input = clip(Math.abs(gauss(r, 2, 3)), 0, 15);
            double age = r.nextDouble() < 0.7 ? clip(gauss(r, 1.5, 1), 0.2, 6) : -Math.log(1 - r.nextDouble()) * 3600;
            double ip = 1 + poisson(r, 5);
            return new BotFeatures(writes, mean, min, input, age, Math.min(50, ip), tel);
        }
        // sophisticated bot imitating a person
        double writes = clip(gauss(r, 25, 12), 6, 100);
        boolean tel = r.nextDouble() < 0.70;
        double mean = Math.exp(gauss(r, Math.log(900), 0.5));
        double min = clip(gauss(r, 250, 120), 60, Math.max(60, mean));
        double input = clip(gauss(r, 35, 20), 0, 200);
        double age = r.nextDouble() < 0.5 ? clip(gauss(r, 20, 15), 1, 120) : -Math.log(1 - r.nextDouble()) * 7200;
        double ip = 1 + poisson(r, 3);
        return new BotFeatures(writes, mean, min, input, age, Math.min(50, ip), tel);
    }

    private static double gauss(Random r, double mean, double sd) {
        return mean + sd * r.nextGaussian();
    }

    private static double clip(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int poisson(Random r, double lambda) {
        double l = Math.exp(-lambda);
        int k = 0;
        double p = 1;
        do {
            k++;
            p *= r.nextDouble();
        } while (p > l);
        return k - 1;
    }
}
