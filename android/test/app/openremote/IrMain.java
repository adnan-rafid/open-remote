package app.openremote;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.TreeSet;

/** Prints every IR frame of the given TV files; tools/tests compares them with the Python reference. */
final class IrMain {
    public static void main(String[] files) throws Exception {
        for (String f : files) {
            JSONObject ir = new JSONObject(new String(Files.readAllBytes(Paths.get(f)), StandardCharsets.UTF_8)).optJSONObject("ir");
            if (ir == null) continue;
            for (String k : new TreeSet<>(ir.getJSONObject("keys").keySet())) {
                int[] held = IrCodes.frame(ir, k, true);
                long total = 0;
                for (int v : held) { if (v <= 0) throw new IllegalStateException(f + " " + k); total += v; }
                if (held.length % 2 == 0 || total > 2000000) throw new IllegalStateException(f + " " + k + " held " + total);
                System.out.println(k + " " + IrCodes.carrier(ir) + " " + Arrays.toString(IrCodes.frame(ir, k, false)).replace(" ", ""));
            }
        }
    }
}
