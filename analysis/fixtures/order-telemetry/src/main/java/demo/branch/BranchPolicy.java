package demo.branch;

public final class BranchPolicy {
    public static int choose(int rows) {
        return rows < 0 ? BranchRun.mark(-1) : rows == 0 ? BranchRun.mark(0) : BranchRun.mark(1);
    }

    public static int shared(int rows, boolean approved) {
        return rows == 1 && approved ? BranchRun.mark(1) : BranchRun.mark(0);
    }
}
