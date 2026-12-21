import java.lang.instrument.Instrumentation;

/** A `-javaagent` that sets `dgpuj.agent`. */
public class Agent {
    public static void premain(String args, Instrumentation inst) {
        System.setProperty("dgpuj.agent", "ran");
    }
}
