package org.example.flink.model;

/**
 * 窗口聚合累加器：在 Flink 状态里随窗口滚动更新，窗口结束时输出 TrainingStat。
 */
public class StatAcc {

    private long trainingId;
    private int count;
    private long scoreSum;
    private int good;
    private int pass;
    private int fail;

    public StatAcc() {
    }

    public long getTrainingId() {
        return trainingId;
    }

    public void setTrainingId(long trainingId) {
        this.trainingId = trainingId;
    }

    public int getCount() {
        return count;
    }

    public void setCount(int count) {
        this.count = count;
    }

    public long getScoreSum() {
        return scoreSum;
    }

    public void setScoreSum(long scoreSum) {
        this.scoreSum = scoreSum;
    }

    public int getGood() {
        return good;
    }

    public void setGood(int good) {
        this.good = good;
    }

    public int getPass() {
        return pass;
    }

    public void setPass(int pass) {
        this.pass = pass;
    }

    public int getFail() {
        return fail;
    }

    public void setFail(int fail) {
        this.fail = fail;
    }
}
