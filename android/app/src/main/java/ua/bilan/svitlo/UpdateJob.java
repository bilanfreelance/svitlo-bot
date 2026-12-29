package ua.bilan.svitlo;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Періодична перевірка графіка (кожні ~15 хвилин). */
public class UpdateJob extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            Updater.runAll(getApplicationContext(), false, "запасна перевірка");
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
