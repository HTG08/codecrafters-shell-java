import java.io.File;
import java.io.PrintWriter;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.Completer;
import org.jline.reader.Candidate;
import org.jline.reader.Parser;
import org.jline.reader.ParsedLine;
import org.jline.reader.LineReader.Option;

public class Main {

    private static String currentDirectory = System.getProperty("user.dir");

    // --- STATIC MAP REGISTRY FOR CUSTOM COMPLETIONS ---
    private static java.util.Map<String, String> completionRegistry = new java.util.HashMap<>();

    // --- JOB MANAGEMENT STRUCTURES ---
    private static List<Job> backgroundJobs = new ArrayList<>();

    private static class Job {
        int jobNumber;
        long pid;
        String commandString;
        String status;
        Process process;

        public Job(int jobNumber, long pid, String commandString, String status, Process process) {
            this.jobNumber = jobNumber;
            this.pid = pid;
            this.commandString = commandString;
            this.status = status;
            this.process = process;
        }
    }

    // --- REAPING HELPER LOGIC USED BY BOTH PROMPT & BUILTIN ---
    private static void reapCompletedJobs(boolean printRunning) {
        int totalJobs = backgroundJobs.size();
        for (int i = 0; i < totalJobs; i++) {
            Job job = backgroundJobs.get(i);

            if (job.status.equals("Running") && !job.process.isAlive()) {
                job.status = "Done";
                if (job.commandString.endsWith(" &")) {
                    job.commandString = job.commandString.substring(0, job.commandString.length() - 2);
                }
            }

            if (job.status.equals("Done") || printRunning) {
                String marker = " ";
                if (i == totalJobs - 1) {
                    marker = "+";
                } else if (i == totalJobs - 2) {
                    marker = "-";
                }

                String statusPadded = String.format("%-24s", job.status);
                System.out.println("[" + job.jobNumber + "]" + marker + "  " + statusPadded + job.commandString);
            }
        }

        Iterator<Job> iterator = backgroundJobs.iterator();
        while (iterator.hasNext()) {
            if (iterator.next().status.equals("Done")) {
                iterator.remove();
            }
        }
    }

    // --- THE JLINE BYPASS PARSER ---
    private static org.jline.reader.impl.DefaultParser createParser() {
        org.jline.reader.impl.DefaultParser parser = new org.jline.reader.impl.DefaultParser();
        parser.setEscapeChars(new char[0]);
        return parser;
    }

    private static String findExecutable(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) {
            return null;
        }

        String[] paths = pathEnv.split(File.pathSeparator);
        for (String dir : paths) {
            File file = new File(dir, command);
            if (file.exists() && file.isFile() && file.canExecute()) {
                return file.getAbsolutePath();
            }
        }
        return null;
    }

    // --- YOUR EXACT PARSE COMMAND LOGIC ---
    private static List<String> parseCommand(String input) {
        List<String> args = new ArrayList<>();
        StringBuilder current = new StringBuilder();

        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (inSingleQuotes) {
                if (c == '\'') {
                    inSingleQuotes = false;
                } else {
                    current.append(c);
                }
            } else if (inDoubleQuotes) {
                if (c == '\\') {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '"' || next == '\\' || next == '$') {
                            current.append(next);
                            i++;
                        } else {
                            current.append('\\');
                        }
                    } else {
                        current.append('\\');
                    }
                } else if (c == '"') {
                    inDoubleQuotes = false;
                } else {
                    current.append(c);
                }
            } else {
                if (c == '\\') {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        current.append(next);
                        i++;
                    }
                } else if (c == '\'') {
                    inSingleQuotes = true;
                } else if (c == '"') {
                    inDoubleQuotes = true;
                } else if (Character.isWhitespace(c)) {
                    if (current.length() > 0) {
                        args.add(current.toString());
                        current.setLength(0);
                    }
                } else {
                    current.append(c);
                }
            }
        }

        if (current.length() > 0) {
            args.add(current.toString());
        }
        return args;
    }

    public static void main(String[] args) throws Exception {
        // --- AUTOCOMPLETE COMPLETER ---
        final String[] lastWord = { "" };
        final int[] tabCount = { 0 };

        Completer completer = (reader1, line, candidates) -> {
            String word = line.word();

            if (word.equals(lastWord[0])) {
                tabCount[0]++;
            } else {
                lastWord[0] = word;
                tabCount[0] = 1;
            }

            java.util.Set<String> matches = new java.util.TreeSet<>();
            List<String> words = line.words();

            if (words.size() > 0 && completionRegistry.containsKey(words.get(0))) {
                String scriptPath = completionRegistry.get(words.get(0));
                try {
                    String cmdName = words.get(0);
                    String currentWord = word;

                    int currentWordIndex = line.wordIndex();
                    String previousWord = "";
                    if (currentWordIndex > 1 && (currentWordIndex - 1) < words.size()) {
                        previousWord = words.get(currentWordIndex - 1);
                    } else if (currentWordIndex == 1 && words.size() > 0) {
                        previousWord = words.get(0);
                    }

                    List<String> processArgs = new ArrayList<>();
                    processArgs.add(scriptPath);
                    processArgs.add(cmdName);
                    processArgs.add(currentWord);
                    processArgs.add(previousWord);

                    ProcessBuilder pb = new ProcessBuilder(processArgs);
                    pb.directory(new File(currentDirectory));

                    java.util.Map<String, String> env = pb.environment();
                    env.put("COMP_LINE", line.line());
                    env.put("COMP_POINT", String.valueOf(line.cursor()));

                    Process process = pb.start();

                    try (java.io.BufferedReader reader2 = new java.io.BufferedReader(
                            new java.io.InputStreamReader(process.getInputStream()))) {
                        String lineOutput;
                        while ((lineOutput = reader2.readLine()) != null) {
                            lineOutput = lineOutput.trim();
                            if (!lineOutput.isEmpty() && lineOutput.startsWith(word)) {
                                matches.add(lineOutput);
                            }
                        }
                    }
                    process.waitFor();
                } catch (Exception e) {
                }
            }

            if (matches.isEmpty()) {
                if (line.words().size() <= 1 && !word.isEmpty()) {
                    List<String> builtins = List.of("echo", "exit", "pwd", "cd", "type", "complete", "jobs");
                    for (String builtin : builtins) {
                        if (builtin.startsWith(word)) {
                            matches.add(builtin);
                        }
                    }

                    String pathEnv = System.getenv("PATH");
                    if (pathEnv != null) {
                        String[] paths = pathEnv.split(File.pathSeparator);
                        for (String dirPath : paths) {
                            File dir = new File(dirPath);
                            if (dir.exists() && dir.isDirectory()) {
                                File[] files = dir.listFiles();
                                if (files != null) {
                                    for (File file : files) {
                                        if (file.isFile() && file.canExecute() && file.getName().startsWith(word)) {
                                            matches.add(file.getName());
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (line.words().size() > 1 || (line.words().size() == 1 && word.isEmpty())) {
                    String targetDirPath = currentDirectory;
                    String prefix = word;

                    if (word.contains("/")) {
                        int lastSlashIdx = word.lastIndexOf('/');
                        String nestedDir = word.substring(0, lastSlashIdx + 1);
                        prefix = word.substring(lastSlashIdx + 1);

                        File relativeTarget = new File(currentDirectory, nestedDir);
                        targetDirPath = relativeTarget.getAbsolutePath();
                    }

                    File dir = new File(targetDirPath);
                    if (dir.exists() && dir.isDirectory()) {
                        File[] files = dir.listFiles();
                        if (files != null) {
                            for (File file : files) {
                                if (file.getName().startsWith(prefix)) {
                                    String contextPrefix = word.contains("/")
                                            ? word.substring(0, word.lastIndexOf('/') + 1)
                                            : "";
                                    if (file.isDirectory()) {
                                        matches.add(contextPrefix + file.getName() + "/");
                                    } else {
                                        matches.add(contextPrefix + file.getName());
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (matches.isEmpty()) {
                reader1.getTerminal().writer().print("\u0007");
                reader1.getTerminal().writer().flush();
            } else if (matches.size() == 1) {
                String singleMatch = matches.iterator().next();
                boolean shouldAppendSpace = !singleMatch.endsWith("/");
                candidates.add(new Candidate(singleMatch, singleMatch, null, null, null, null, shouldAppendSpace));
            } else {
                boolean isFromCustomScript = words.size() > 0 && completionRegistry.containsKey(words.get(0));

                if (isFromCustomScript) {
                    String lcp = null;
                    for (String match : matches) {
                        if (lcp == null) {
                            lcp = match;
                        } else {
                            int j = 0;
                            while (j < lcp.length() && j < match.length() && lcp.charAt(j) == match.charAt(j)) {
                                j++;
                            }
                            lcp = lcp.substring(0, j);
                        }
                    }

                    if (lcp != null && lcp.length() > word.length()) {
                        candidates.add(new Candidate(lcp, lcp, null, null, null, null, false));
                        tabCount[0] = 0;
                    } else {
                        if (tabCount[0] == 1) {
                            reader1.getTerminal().writer().print("\u0007");
                            reader1.getTerminal().writer().flush();
                        } else {
                            System.out.println();
                            System.out.println(String.join("  ", matches));

                            reader1.callWidget(LineReader.REDRAW_LINE);
                            reader1.callWidget(LineReader.REDISPLAY);
                            tabCount[0] = 0;
                        }
                    }
                } else {
                    String lcp = null;
                    for (String match : matches) {
                        String rawMatch = match.endsWith("/") ? match.substring(0, match.length() - 1) : match;
                        if (lcp == null) {
                            lcp = rawMatch;
                        } else {
                            int j = 0;
                            while (j < lcp.length() && j < rawMatch.length() && lcp.charAt(j) == rawMatch.charAt(j)) {
                                j++;
                            }
                            lcp = lcp.substring(0, j);
                        }
                    }

                    if (lcp != null && lcp.length() > word.length()) {
                        candidates.add(new Candidate(lcp, lcp, null, null, null, null, false));
                        tabCount[0] = 0;
                    } else {
                        if (tabCount[0] == 1) {
                            reader1.getTerminal().writer().print("\u0007");
                            reader1.getTerminal().writer().flush();
                        } else {
                            java.util.Set<String> displayNames = new java.util.TreeSet<>();
                            for (String m : matches) {
                                if (word.contains("/")) {
                                    String cleanName = m.substring(m.lastIndexOf('/') + 1);
                                    if (cleanName.isEmpty()) {
                                        String trimmed = m.substring(0, m.length() - 1);
                                        cleanName = trimmed.substring(trimmed.lastIndexOf('/') + 1) + "/";
                                    }
                                    displayNames.add(cleanName);
                                } else {
                                    displayNames.add(m);
                                }
                            }

                            System.out.println();
                            System.out.println(String.join("  ", displayNames));

                            reader1.callWidget(LineReader.REDRAW_LINE);
                            reader1.callWidget(LineReader.REDISPLAY);
                            tabCount[0] = 0;
                        }
                    }
                }
            }
        };

        LineReader reader = LineReaderBuilder.builder()
                .completer(completer)
                .parser(createParser())
                .option(Option.AUTO_MENU, false)
                .build();

        while (true) {
            String input;
            try {
                reapCompletedJobs(false);
                input = reader.readLine("$ ");
            } catch (Exception e) {
                break;
            }

            List<String> parts = parseCommand(input);

            if (parts.isEmpty()) {
                continue;
            }

            String command = parts.get(0).trim();

            if (command.equals("exit")) {
                break;
            } else if (command.equals("echo")) {
                String stdoutFile = null;
                String stderrFile = null;
                boolean stdoutAppend = false;
                boolean stderrAppend = false;

                List<String> echoArgs = new ArrayList<>();

                for (int i = 1; i < parts.size(); i++) {
                    String token = parts.get(i);
                    if (token.equals(">") || token.equals("1>")) {
                        stdoutFile = parts.get(i + 1);
                        stdoutAppend = false;
                        i++;
                    } else if (token.equals(">>") || token.equals("1>>")) {
                        stdoutFile = parts.get(i + 1);
                        stdoutAppend = true;
                        i++;
                    } else if (token.equals("2>")) {
                        stderrFile = parts.get(i + 1);
                        stderrAppend = false;
                        i++;
                    } else if (token.equals("2>>")) {
                        stderrFile = parts.get(i + 1);
                        stderrAppend = true;
                        i++;
                    } else {
                        echoArgs.add(token);
                    }
                }

                String output = String.join(" ", echoArgs);

                if (stdoutFile != null) {
                    File file = new File(stdoutFile);
                    if (!file.isAbsolute()) {
                        file = new File(currentDirectory, stdoutFile);
                    }
                    try (FileWriter writer = new FileWriter(file, stdoutAppend)) {
                        writer.write(output + System.lineSeparator());
                    }
                } else {
                    System.out.println(output);
                }

                if (stderrFile != null) {
                    File file = new File(stderrFile);
                    if (!file.isAbsolute()) {
                        file = new File(currentDirectory, stderrFile);
                    }
                    if (stderrAppend) {
                        new java.io.FileWriter(file, true).close();
                    } else {
                        new PrintWriter(file).close();
                    }
                }
            } else if (command.equals("pwd")) {
                System.out.println(currentDirectory);
            } else if (command.equals("jobs")) {
                reapCompletedJobs(true);
            } else if (command.equals("cd")) {
                if (parts.size() < 2) {
                    continue;
                }

                String path = parts.get(1);
                if (path.equals("~")) {
                    currentDirectory = System.getenv("HOME");
                } else {
                    File dir = new File(path);
                    if (!dir.isAbsolute()) {
                        dir = new File(currentDirectory, path);
                    }

                    if (dir.exists() && dir.isDirectory()) {
                        currentDirectory = dir.getCanonicalPath();
                    } else {
                        System.out.println("cd: " + path + ": No such file or directory");
                    }
                }
            } else if (command.equals("complete")) {
                if (parts.size() >= 3 && parts.get(1).equals("-p")) {
                    String targetCommand = parts.get(2);
                    if (completionRegistry.containsKey(targetCommand)) {
                        System.out.println(
                                "complete -C '" + completionRegistry.get(targetCommand) + "' " + targetCommand);
                    } else {
                        System.out.println("complete: " + targetCommand + ": no completion specification");
                    }
                } else if (parts.size() >= 4 && parts.get(1).equals("-C")) {
                    String scriptPath = parts.get(2);
                    String targetCommand = parts.get(3);
                    completionRegistry.put(targetCommand, scriptPath);
                } else if (parts.size() >= 3 && parts.get(1).equals("-r")) {
                    String targetCommand = parts.get(2);
                    completionRegistry.remove(targetCommand);
                } else {
                    continue;
                }
            } else if (command.equals("type")) {
                if (parts.size() < 2) {
                    continue;
                }

                String target = parts.get(1).trim();
                if (target.equals("echo") || target.equals("exit") || target.equals("type") || target.equals("pwd")
                        || target.equals("cd") || target.equals("complete") || target.equals("jobs")) {
                    System.out.println(target + " is a shell builtin");
                } else {
                    String executable = findExecutable(target);
                    if (executable != null) {
                        System.out.println(target + " is " + executable);
                    } else {
                        System.out.println(target + ": not found");
                    }
                }
            } else {
                // --- EXTERNAL PIPELINED OR STANDARD COMMAND MANAGEMENT ---
                boolean isBackgroundJob = false;
                if (!parts.isEmpty() && parts.get(parts.size() - 1).equals("&")) {
                    isBackgroundJob = true;
                    parts.remove(parts.size() - 1);
                }

                if (parts.isEmpty()) {
                    continue;
                }

                // Check for Pipeline Operator presence
                int pipeIndex = -1;
                for (int i = 0; i < parts.size(); i++) {
                    if (parts.get(i).equals("|")) {
                        pipeIndex = i;
                        break;
                    }
                }

                if (pipeIndex != -1) {
                    // Extract Left Hand Side and Right Hand Side lists
                    List<String> leftParts = new ArrayList<>(parts.subList(0, pipeIndex));
                    List<String> rightParts = new ArrayList<>(parts.subList(pipeIndex + 1, parts.size()));

                    String leftExec = findExecutable(leftParts.get(0));
                    String rightExec = findExecutable(rightParts.get(0));

                    if (leftExec != null && rightExec != null) {
                        // Create individual ProcessBuilder models
                        ProcessBuilder pbLeft = new ProcessBuilder(leftParts).directory(new File(currentDirectory));
                        ProcessBuilder pbRight = new ProcessBuilder(rightParts).directory(new File(currentDirectory));

                        // Inherit configuration details
                        pbLeft.redirectInput(ProcessBuilder.Redirect.INHERIT);
                        pbLeft.redirectError(ProcessBuilder.Redirect.INHERIT);
                        pbRight.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        pbRight.redirectError(ProcessBuilder.Redirect.INHERIT);

                        // Start pipeline orchestrations safely via startPipeline
                        List<Process> processes = ProcessBuilder.startPipeline(List.of(pbLeft, pbRight));

                        if (isBackgroundJob) {
                            int currentAssignedJobNumber = 1;
                            if (!backgroundJobs.isEmpty()) {
                                int highestNum = 0;
                                for (Job existingJob : backgroundJobs) {
                                    if (existingJob.jobNumber > highestNum) {
                                        highestNum = existingJob.jobNumber;
                                    }
                                }
                                currentAssignedJobNumber = highestNum + 1;
                            }

                            // Track pipeline endpoint process for state tracking safely
                            Process rightProcess = processes.get(processes.size() - 1);
                            System.out.println("[" + currentAssignedJobNumber + "] " + rightProcess.pid());
                            System.out.flush();

                            String commandStr = String.join(" ", parts) + " &";
                            backgroundJobs.add(new Job(currentAssignedJobNumber, rightProcess.pid(), commandStr,
                                    "Running", rightProcess));
                        } else {
                            // Synchronously block until both steps finish executing
                            for (Process p : processes) {
                                p.waitFor();
                            }
                        }
                    } else {
                        if (leftExec == null) {
                            System.out.println(leftParts.get(0) + ": command not found");
                        } else {
                            System.out.println(rightParts.get(0) + ": command not found");
                        }
                    }
                } else {
                    // --- NATIVE NON-PIPELINED SINGLE PROCESS PATH ---
                    String stdoutFile = null;
                    String stderrFile = null;
                    boolean stdoutAppend = false;
                    boolean stderrAppend = false;
                    List<String> commandParts = new ArrayList<>();

                    for (int i = 0; i < parts.size(); i++) {
                        String token = parts.get(i);
                        if (token.equals(">") || token.equals("1>")) {
                            stdoutFile = parts.get(i + 1);
                            stdoutAppend = false;
                            i++;
                        } else if (token.equals(">>") || token.equals("1>>")) {
                            stdoutFile = parts.get(i + 1);
                            stdoutAppend = true;
                            i++;
                        } else if (token.equals("2>")) {
                            stderrFile = parts.get(i + 1);
                            stderrAppend = false;
                            i++;
                        } else if (token.equals("2>>")) {
                            stderrFile = parts.get(i + 1);
                            stderrAppend = true;
                            i++;
                        } else {
                            commandParts.add(token);
                        }
                    }

                    String executable = findExecutable(commandParts.get(0));
                    if (executable != null) {
                        ProcessBuilder pb = new ProcessBuilder(commandParts);
                        pb.directory(new File(currentDirectory));

                        if (stdoutFile != null) {
                            File file = new File(stdoutFile);
                            if (!file.isAbsolute()) {
                                file = new File(currentDirectory, stdoutFile);
                            }
                            pb.redirectOutput(stdoutAppend ? ProcessBuilder.Redirect.appendTo(file)
                                    : ProcessBuilder.Redirect.to(file));
                        } else {
                            pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        }

                        if (stderrFile != null) {
                            File file = new File(stderrFile);
                            if (!file.isAbsolute()) {
                                file = new File(currentDirectory, stderrFile);
                            }
                            pb.redirectError(stderrAppend ? ProcessBuilder.Redirect.appendTo(file)
                                    : ProcessBuilder.Redirect.to(file));
                        } else {
                            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                        }

                        Process process = pb.start();

                        if (isBackgroundJob) {
                            int currentAssignedJobNumber = 1;
                            if (!backgroundJobs.isEmpty()) {
                                int highestNum = 0;
                                for (Job existingJob : backgroundJobs) {
                                    if (existingJob.jobNumber > highestNum) {
                                        highestNum = existingJob.jobNumber;
                                    }
                                }
                                currentAssignedJobNumber = highestNum + 1;
                            }

                            System.out.println("[" + currentAssignedJobNumber + "] " + process.pid());
                            System.out.flush();

                            String commandStr = String.join(" ", commandParts) + " &";
                            backgroundJobs.add(
                                    new Job(currentAssignedJobNumber, process.pid(), commandStr, "Running", process));
                        } else {
                            process.waitFor();
                        }
                    } else {
                        System.out.println(commandParts.get(0) + ": command not found");
                    }
                }
            }
        }
    }
}