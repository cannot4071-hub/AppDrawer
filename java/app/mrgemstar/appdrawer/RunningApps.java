package app.mrgemstar.appdrawer;

import java.util.*;
import java.util.regex.*;

/**
 * Which apps in Recents are still loaded, from the output of "ps" and "dumpsys activity".
 * Each dump is taken a line at a time, so it is never held in memory whole.
 * No Android classes, so it can be tested on a PC.
 *
 * A live process with the app's package name is not enough: a helper ("pkg:push") or a restarted
 * service outlives the app that "Background process limit" closed. So where Android still has the
 * task's activities, one of them must have a process. Where it has none (the app was left with
 * Back), the app's main process must be alive.
 */
final class RunningApps {
    interface Lines { void add(String line); }

    private static final Pattern PROCESS =
            Pattern.compile("\\*(?:APP|PERS)\\*.*ProcessRecord\\{\\S+ \\d+:([^/\\s}]+)/");
    private static final Pattern ACTIVITY =
            Pattern.compile("\\* Hist +#\\d+: ActivityRecord\\{\\S+ u\\d+ \\S+ t(\\d+)");
    private static final Pattern RECENT = Pattern.compile("\\* Recent #\\d+:.*");
    private static final Pattern TASK_ID = Pattern.compile("\\{[0-9a-f]+ #(\\d+) ");
    private static final Pattern AFFINITY = Pattern.compile("\\b[AI]=(?:\\d+:)?([A-Za-z0-9_.]+)");
    private static final Pattern COMPONENT = Pattern.compile(
            "(?:realActivity|mActivityComponent|cmp)=\\{?([A-Za-z0-9_.]+)/");

    private static final class Task {
        int id = -1;
        String pkg;
        boolean exact;          /* pkg came from a component, not just the affinity */
    }

    private final Set<String> alive = new HashSet<String>();    /* full process names */
    private final Map<Integer, Boolean> loaded = new HashMap<Integer, Boolean>();   /* by task */
    private final List<Task> recents = new ArrayList<Task>();
    private int activityTask = -1;      /* whose "app=" line is still to come */

    boolean noProcesses() { return alive.isEmpty(); }

    /** "ps": the name is the last column. */
    final Lines ps = new Lines() {
        public void add(String line) {
            String[] columns = line.trim().split("\\s+");
            alive.add(columns[columns.length - 1]);
        }
    };

    /** "dumpsys activity processes" */
    final Lines processes = new Lines() {
        public void add(String line) {
            Matcher m = PROCESS.matcher(line);
            if (m.find()) alive.add(m.group(1));
        }
    };

    /** "dumpsys activity activities": "app=null" once an activity's process has gone. */
    final Lines activities = new Lines() {
        public void add(String line) {
            Matcher m = ACTIVITY.matcher(line);
            if (m.find()) {
                activityTask = Integer.parseInt(m.group(1));
            } else if (activityTask >= 0 && line.trim().startsWith("app=")) {
                boolean has = !line.trim().equals("app=null");
                if (has || !loaded.containsKey(activityTask)) loaded.put(activityTask, has);
                activityTask = -1;
            }
        }
    };

    /** "dumpsys activity recents" */
    final Lines tasks = new Lines() {
        private Task task;
        public void add(String line) {
            if (RECENT.matcher(line.trim()).matches()) {
                task = new Task();
                recents.add(task);
                Matcher id = TASK_ID.matcher(line);
                if (id.find()) task.id = Integer.parseInt(id.group(1));
                Matcher m = AFFINITY.matcher(line);
                if (m.find()) task.pkg = m.group(1);
            } else if (task != null && !task.exact) {
                Matcher m = COMPONENT.matcher(line);
                if (m.find()) { task.pkg = m.group(1); task.exact = true; }
            }
        }
    };

    /** Packages still loaded, in the order of Recents. */
    Set<String> found() {
        Set<String> out = new LinkedHashSet<String>();
        for (Task t : recents) {
            if (t.pkg == null) continue;
            Boolean has = loaded.get(t.id);
            if (has != null ? has : alive.contains(t.pkg)) out.add(t.pkg);
        }
        return out;
    }
}
