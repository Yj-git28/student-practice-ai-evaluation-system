package org.example.flink.function;

import org.apache.flink.api.common.functions.AggregateFunction;
import org.example.flink.model.ScoredEvent;
import org.example.flink.model.StatAcc;

/**
 * 窗口内逐条累加：提交数、分数总和、三个分数段计数。
 * 分数段口径：优 >=85；及格 60-84；不及格 <60。
 */
public class StatAggregate implements AggregateFunction<ScoredEvent, StatAcc, StatAcc> {

    @Override
    public StatAcc createAccumulator() {
        return new StatAcc();
    }

    @Override
    public StatAcc add(ScoredEvent event, StatAcc acc) {
        acc.setTrainingId(event.getTrainingId());
        acc.setCount(acc.getCount() + 1);
        acc.setScoreSum(acc.getScoreSum() + event.getAiScore());
        int score = event.getAiScore();
        if (score >= 85) {
            acc.setGood(acc.getGood() + 1);
        } else if (score >= 60) {
            acc.setPass(acc.getPass() + 1);
        } else {
            acc.setFail(acc.getFail() + 1);
        }
        return acc;
    }

    @Override
    public StatAcc getResult(StatAcc accumulator) {
        return accumulator;
    }

    @Override
    public StatAcc merge(StatAcc a, StatAcc b) {
        a.setCount(a.getCount() + b.getCount());
        a.setScoreSum(a.getScoreSum() + b.getScoreSum());
        a.setGood(a.getGood() + b.getGood());
        a.setPass(a.getPass() + b.getPass());
        a.setFail(a.getFail() + b.getFail());
        return a;
    }
}
