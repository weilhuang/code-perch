import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;

/** 只在独立 Xvfb 上读夹具的复制结果，以核对 IDE 实际选中的源码。 */
class ReadSelection {
    public static void main(String[] args) throws Exception {
        System.out.print(
                Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor));
    }
}
