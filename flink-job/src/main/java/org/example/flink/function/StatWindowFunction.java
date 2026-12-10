package org.example.flink.function;

import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.example.flink.model.StatAcc;
import org.example.flink.model.TrainingStat;

/**
 * 窗口结束时把累加器整理成 TrainingStat，补上窗口起止时间。
 */
public class StatWindowFunction extends ProcessWindowFunction<StatAcc, TrainingStat, Long, TimeWindow> {

    @Override
    public void process(Long trainingId, Context context, Iterable<StatAcc> elements,
                        org.apache.flink.util.Collector<TrainingStat> out) {
        StatAcc acc = elements.iterator().next();
        TrainingStat stat = new TrainingStat();
        stat.setTrainingId(trainingId);
        stat.setWindowStart(context.window().getStart());
        stat.setWindowEnd(context.window().getEnd());
        stat.setSubmitCount(acc.getCount());
        double avg = acc.getCount() == 0 ? 0.0
                : Math.round((double) acc.getScoreSum() * 10.0 / acc.getCount()) / 10.0;
        stat.setAvgScore(avg);
        stat.setGoodCount(acc.getGood());
        stat.setPassCount(acc.getPass());
        stat.setFailCount(acc.getFail());
        out.collect(stat);
    }
}
