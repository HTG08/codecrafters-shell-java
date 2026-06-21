import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.io.OutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.Completer;
import org.jline.reader.Candidate;
import org.jline.reader.LineReader.Option;

public class Main {

    private static final List<BackgroundJob> activeJobs = new ArrayList<>();
    private static final java.util.Map<String, String> completionRegistry = new java.util.HashMap<>();

    private static class BackgroundJob {
        int id;
        Process process;
        String fullCommand;

        public BackgroundJob(int id, Process process, String fullCommand) {
            this.id = id;
            this.process = process;
            this.fullCommand = fullCommand;
        }
    }

    // Helper to find the longest common prefix among strings
    private static String findLongestCommonPrefix(java.util.Set<String> matches) {
        if (matches == null || matches.isEmpty())
            return "";
        List<String> list = new ArrayList<>(matches);
        String longestPrefix = list.get(0);
        for (int i = 1; i < list.size(); i++) {
            String current = list.get(i);
            int j = 0;
            while (j < longestPrefix.length() && j < current.length() && longestPrefix.charAt(j) == current.charAt(j)) {
                j++;
            }
            longestPrefix = longestPrefix.substring(0, j);
            if (longestPrefix.isEmpty())
                break;
        }
        return longestPrefix;
    }

    public static void main(String[] args) throws Exception {
        if (args.length >= 2 && args[0].equals("-c")) {
            executeSingleCommandLine(args[1]);
            System.exit(0);
        }

        // Keep track of state for double-tab completion menu display
        final String[] lastWordChecked = { "" };

        Completer completer = (reader1, line, candidates) -> {
            String word = line.word();
            java.util.Set<String> matches = new java.util.TreeSet<>();
            List<String> words = line.words();

            String firstWord = words.isEmpty() ? "" : words.get(0);
            boolean isCompletingCommand = words.size() <= 1 && !word.isEmpty();
            boolean isCompletingArguments = words.size() > 1 || (words.size() == 1 && word.isEmpty());
            boolean hasCustomCompleter = !firstWord.isEmpty() && completionRegistry.containsKey(firstWord);

            if (hasCustomCompleter && isCompletingArguments) {
                String scriptPath = completionRegistry.get(firstWord);
                try {
                    String cmdName = firstWord;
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

                    ProcessBuilder pb = new ProcessBuilder(processArgs)
                            .directory(new File(System.getProperty("user.dir")));
                    java.util.Map<String, String> env = pb.environment();
                    env.put("COMP_LINE", line.line());
                    env.put("COMP_POINT", String.valueOf(line.cursor()));

                    Process process = pb.start();
                    try (java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(process.getInputStream()))) {
                        String lineOutput;
                        while ((lineOutput = r.readLine()) != null) {
                            lineOutput = lineOutput.trim();
                            if (!lineOutput.isEmpty() && lineOutput.startsWith(word)) {
                                matches.add(lineOutput);
                            }
                        }
                    }
                    process.waitFor();
                } catch (Exception e) {
                }
            } else if (isCompletingCommand) {
                List<String> builtins = List.of("echo", "exit", "pwd", "cd", "type", "complete", "jobs");
                for (String b : builtins) {
                    if (b.startsWith(word))
                        matches.add(b);
                }
                String pathEnv = System.getenv("PATH");
                if (pathEnv != null) {
                    for (String dirPath : pathEnv.split(":")) {
                        File dir = new File(dirPath);
                        if (dir.exists() && dir.isDirectory()) {
                            File[] files = dir.listFiles();
                            if (files != null) {
                                for (File f : files) {
                                    if (f.isFile() && f.canExecute() && f.getName().startsWith(word)) {
                                        matches.add(f.getName());
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (matches.isEmpty()) {
                System.err.print("\u0007");
                System.err.flush();
                lastWordChecked[0] = "";
            } else if (matches.size() > 1) {
                String lcp = findLongestCommonPrefix(matches);
                if (lcp.length() > word.length()) {
                    // Completes inline up to the longest shared prefix string
                    candidates.add(new Candidate(lcp, lcp, null, null, null, null, false));
                    lastWordChecked[0] = "";
                } else {
                    // No new characters could be unique, it's a multi-match collision.
                    // If this is the second consecutive tab on the same prefix, display options!
                    if (lastWordChecked[0].equals(word)) {

                        reader1.getTerminal().writer().println();
                        reader1.getTerminal().writer().println(
                                String.join("  ", matches));
                        reader1.getTerminal().flush();

                        reader1.callWidget(LineReader.REDRAW_LINE);
                        reader1.callWidget(LineReader.REDISPLAY);

                        lastWordChecked[0] = "";

                    } else {

                        System.err.print("\u0007");
                        System.err.flush();
                        lastWordChecked[0] = word;
                    }
                }
            } else {
                // Unique standalone match path
                for (String match : matches) {
                    boolean shouldAppendSpace = !match.endsWith("/");
                    candidates.add(new Candidate(match, match, null, null, null, null, shouldAppendSpace));
                }
                lastWordChecked[0] = "";
            }
        };

        org.jline.reader.impl.DefaultParser parser = new org.jline.reader.impl.DefaultParser();
        parser.setEscapeChars(new char[0]);

        LineReader reader = LineReaderBuilder.builder()
                .completer(completer)
                .parser(parser)
                .option(Option.AUTO_MENU, false)
                .build();

        while (true) {
            List<BackgroundJob> toRemove = new ArrayList<>();
            for (int i = 0; i < activeJobs.size(); i++) {
                BackgroundJob job = activeJobs.get(i);
                if (!job.process.isAlive()) {
                    String paddedStatus = String.format("%-24s", "Done");
                    char statusChar = (i == activeJobs.size() - 1) ? '+' : ((i == activeJobs.size() - 2) ? '-' : ' ');
                    System.out.println("[" + job.id + "]" + statusChar + "  " + paddedStatus + job.fullCommand);
                    toRemove.add(job);
                }
            }
            activeJobs.removeAll(toRemove);

            String input;
            try {
                input = reader.readLine("$ ");
            } catch (Exception e) {
                break;
            }

            input = input.trim();
            if (input.isEmpty())
                continue;

            executeSingleCommandLine(input);
        }
    }

    private static void executeSingleCommandLine(String input) throws Exception {
        List<String> parts = parseArguments(input);
        if (parts.isEmpty())
            return;

        boolean isBackgroundJob = false;
        if (parts.get(parts.size() - 1).equals("&")) {
            isBackgroundJob = true;
            parts.remove(parts.size() - 1);
        }

        if (parts.isEmpty())
            return;

        boolean hasPipe = parts.contains("|");
        if (hasPipe) {
            handlePipeline(parts);
            return;
        }

        String command = parts.get(0);

        // Track custom built-in registrations for programmable completion
        if (command.equals("complete")) {
            if (parts.size() >= 3 && parts.get(1).equals("-p")) {
                String targetCommand = parts.get(2);
                if (completionRegistry.containsKey(targetCommand)) {
                    System.out.println("complete -C '" + completionRegistry.get(targetCommand) + "' " + targetCommand);
                } else
                    System.out.println("complete: " + targetCommand + ": no completion specification");
            } else if (parts.size() >= 4 && parts.get(1).equals("-C")) {
                completionRegistry.put(parts.get(3), parts.get(2));
            } else if (parts.size() >= 3 && parts.get(1).equals("-r")) {
                completionRegistry.remove(parts.get(2));
            }
            return;
        }

        String stdoutFile = null;
        String stderrFile = null;
        boolean appendStdout = false;
        boolean appendStderr = false;

        List<String> commandArgs = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            String token = parts.get(i);
            if (token.equals(">") || token.equals("1>")) {
                if (i + 1 < parts.size())
                    stdoutFile = parts.get(++i);
            } else if (token.equals(">>") || token.equals("1>>")) {
                if (i + 1 < parts.size()) {
                    stdoutFile = parts.get(++i);
                    appendStdout = true;
                }
            } else if (token.equals("2>")) {
                if (i + 1 < parts.size())
                    stderrFile = parts.get(++i);
            } else if (token.equals("2>>")) {
                if (i + 1 < parts.size()) {
                    stderrFile = parts.get(++i);
                    appendStderr = true;
                }
            } else {
                commandArgs.add(token);
            }
        }

        if (commandArgs.isEmpty())
            return;
        command = commandArgs.get(0);

        java.io.PrintStream originalOut = System.out;
        java.io.PrintStream originalErr = System.err;
        java.io.PrintStream customOutStream = null;
        java.io.PrintStream customErrStream = null;

        try {
            if (stdoutFile != null) {
                File f = new File(stdoutFile);
                if (f.getParentFile() != null)
                    f.getParentFile().mkdirs();
                customOutStream = new java.io.PrintStream(new java.io.FileOutputStream(f, appendStdout));
                System.setOut(customOutStream);
            }
            if (stderrFile != null) {
                File f = new File(stderrFile);
                if (f.getParentFile() != null)
                    f.getParentFile().mkdirs();
                customErrStream = new java.io.PrintStream(new java.io.FileOutputStream(f, appendStderr));
                System.setErr(customErrStream);
            }

            if (command.equals("exit")) {
                System.exit(0);
            } else if (command.equals("echo")) {
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i < commandArgs.size(); i++) {
                    sb.append(commandArgs.get(i));
                    if (i < commandArgs.size() - 1)
                        sb.append(" ");
                }
                System.out.println(sb.toString());
            } else if (command.equals("type")) {
                if (commandArgs.size() > 1) {
                    String targetCommand = commandArgs.get(1);
                    if (List.of("echo", "exit", "type", "pwd", "cd", "jobs", "complete").contains(targetCommand)) {
                        System.out.println(targetCommand + " is a shell builtin");
                    } else {
                        String pathToFile = getPathToCommand(targetCommand);
                        if (pathToFile != null)
                            System.out.println(targetCommand + " is " + pathToFile);
                        else
                            System.out.println(targetCommand + ": not found");
                    }
                }
            } else if (command.equals("pwd")) {
                System.out.println(System.getProperty("user.dir"));
            } else if (command.equals("cd")) {
                if (commandArgs.size() > 1) {
                    String targetPathStr = commandArgs.get(1);
                    if (targetPathStr.equals("~")) {
                        targetPathStr = System.getenv("HOME") != null ? System.getenv("HOME")
                                : System.getProperty("user.home");
                    }
                    Path currentPath = Paths.get(System.getProperty("user.dir"));
                    Path newPath = currentPath.resolve(targetPathStr).normalize();
                    if (Files.isDirectory(newPath)) {
                        System.setProperty("user.dir", newPath.toString());
                    } else {
                        System.out.println("cd: " + targetPathStr + ": No such file or directory");
                    }
                }
            } else if (command.equals("jobs")) {
                List<BackgroundJob> doneInJobs = new ArrayList<>();
                for (int i = 0; i < activeJobs.size(); i++) {
                    BackgroundJob job = activeJobs.get(i);
                    String statusStr = job.process.isAlive() ? "Running" : "Done";
                    String paddedStatus = String.format("%-24s", statusStr);
                    char statusChar = (i == activeJobs.size() - 1) ? '+' : ((i == activeJobs.size() - 2) ? '-' : ' ');

                    if (statusStr.equals("Done")) {
                        System.out.println("[" + job.id + "]" + statusChar + "  " + paddedStatus + job.fullCommand);
                        doneInJobs.add(job);
                    } else {
                        System.out.println(
                                "[" + job.id + "]" + statusChar + "  " + paddedStatus + job.fullCommand + " &");
                    }
                }
                activeJobs.removeAll(doneInJobs);
            } else {
                String pathToFile = getPathToCommand(command);
                if (pathToFile != null) {
                    try {
                        ProcessBuilder pb = new ProcessBuilder(commandArgs);
                        pb.directory(new File(System.getProperty("user.dir")));
                        pb.redirectOutput(stdoutFile != null
                                ? (appendStdout ? ProcessBuilder.Redirect.appendTo(new File(stdoutFile))
                                        : ProcessBuilder.Redirect.to(new File(stdoutFile)))
                                : ProcessBuilder.Redirect.INHERIT);
                        pb.redirectError(stderrFile != null
                                ? (appendStderr ? ProcessBuilder.Redirect.appendTo(new File(stderrFile))
                                        : ProcessBuilder.Redirect.to(new File(stderrFile)))
                                : ProcessBuilder.Redirect.INHERIT);
                        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                        Process process = pb.start();

                        if (isBackgroundJob) {
                            int assignedJobId = 1;
                            while (true) {
                                boolean idInUse = false;
                                for (BackgroundJob job : activeJobs) {
                                    if (job.id == assignedJobId) {
                                        idInUse = true;
                                        break;
                                    }
                                }
                                if (!idInUse)
                                    break;
                                assignedJobId++;
                            }
                            String fullCmdStr = String.join(" ", commandArgs);
                            activeJobs.add(new BackgroundJob(assignedJobId, process, fullCmdStr));
                            System.out.println("[" + assignedJobId + "] " + process.pid());
                        } else {
                            process.waitFor();
                        }
                    } catch (Exception e) {
                        System.out.println(command + ": command not found");
                    }
                } else {
                    System.out.println(command + ": command not found");
                }
            }
        } finally {
            if (customOutStream != null)
                customOutStream.close();
            if (customErrStream != null)
                customErrStream.close();
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
    }

    private static boolean isBuiltin(String cmd) {
        return List.of(
                "echo",
                "exit",
                "type",
                "pwd",
                "cd",
                "jobs",
                "complete").contains(cmd);
    }

    private static boolean pipelineContainsBuiltin(List<List<String>> commands) {
        for (List<String> cmd : commands) {
            if (!cmd.isEmpty() && isBuiltin(cmd.get(0))) {
                return true;
            }
        }
        return false;
    }

    private static String executeBuiltinCapture(List<String> args) {
        if (args.isEmpty()) {
            return "";
        }

        String command = args.get(0);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PrintStream oldOut = System.out;

        try {
            System.setOut(new PrintStream(baos));

            if (command.equals("echo")) {

                for (int i = 1; i < args.size(); i++) {
                    if (i > 1)
                        System.out.print(" ");
                    System.out.print(args.get(i));
                }
                System.out.println();

            } else if (command.equals("pwd")) {

                System.out.println(System.getProperty("user.dir"));

            } else if (command.equals("type")) {

                if (args.size() > 1) {
                    String target = args.get(1);

                    if (isBuiltin(target)) {
                        System.out.println(target + " is a shell builtin");
                    } else {
                        String path = getPathToCommand(target);

                        if (path != null) {
                            System.out.println(target + " is " + path);
                        } else {
                            System.out.println(target + ": not found");
                        }
                    }
                }

            } else if (command.equals("jobs")) {

                for (int i = 0; i < activeJobs.size(); i++) {
                    BackgroundJob job = activeJobs.get(i);

                    String status = job.process.isAlive()
                            ? "Running"
                            : "Done";

                    String padded = String.format("%-24s", status);

                    char statusChar = (i == activeJobs.size() - 1)
                            ? '+'
                            : ((i == activeJobs.size() - 2)
                                    ? '-'
                                    : ' ');

                    System.out.println(
                            "[" + job.id + "]"
                                    + statusChar
                                    + "  "
                                    + padded
                                    + job.fullCommand);
                }
            }

        } finally {
            System.out.flush();
            System.setOut(oldOut);
        }

        return baos.toString();
    }

    private static void runNativePipeline(List<List<String>> commands)
            throws Exception {

        List<ProcessBuilder> builders = new ArrayList<>();

        for (List<String> cmd : commands) {

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(new File(System.getProperty("user.dir")));

            builders.add(pb);
        }

        builders.get(0).redirectInput(ProcessBuilder.Redirect.INHERIT);

        builders.get(builders.size() - 1)
                .redirectOutput(ProcessBuilder.Redirect.INHERIT);

        builders.get(builders.size() - 1)
                .redirectError(ProcessBuilder.Redirect.INHERIT);

        List<Process> processes = ProcessBuilder.startPipeline(builders);

        processes.get(processes.size() - 1).waitFor();
    }

    private static void handlePipeline(List<String> parts) {

        List<List<String>> commands = new ArrayList<>();
        List<String> current = new ArrayList<>();

        for (String token : parts) {

            if (token.equals("|")) {
                commands.add(new ArrayList<>(current));
                current.clear();
            } else {
                current.add(token);
            }
        }

        if (!current.isEmpty()) {
            commands.add(current);
        }

        try {

            if (!pipelineContainsBuiltin(commands)) {
                runNativePipeline(commands);
                return;
            }
            String pipeInput = "";

            for (int i = 0; i < commands.size(); i++) {

                List<String> cmd = commands.get(i);
                String command = cmd.get(0);

                boolean last = (i == commands.size() - 1);

                if (isBuiltin(command)) {

                    pipeInput = executeBuiltinCapture(cmd);

                    if (last) {
                        System.out.print(pipeInput);
                    }

                } else {

                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.directory(new File(System.getProperty("user.dir")));

                    Process process = pb.start();

                    if (!pipeInput.isEmpty()) {
                        try (OutputStream os = process.getOutputStream()) {
                            os.write(pipeInput.getBytes());
                        }
                    } else {
                        process.getOutputStream().close();
                    }

                    ByteArrayOutputStream baos = new ByteArrayOutputStream();

                    try (InputStream is = process.getInputStream()) {
                        byte[] buffer = new byte[8192];
                        int n;

                        while ((n = is.read(buffer)) != -1) {
                            baos.write(buffer, 0, n);
                        }
                    }

                    process.waitFor();

                    pipeInput = baos.toString();

                    if (last) {
                        System.out.print(pipeInput);
                    }
                }
            }

        } catch (Exception e) {
            System.out.println("Pipeline execution error");
        }
    }

    private static List<String> parseArguments(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder currentToken = new StringBuilder();
        boolean inSingleQuotes = false, inDoubleQuotes = false, escaped = false, buildingToken = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (escaped) {
                currentToken.append(c);
                escaped = false;
                buildingToken = true;
            } else if (inSingleQuotes) {
                if (c == '\'')
                    inSingleQuotes = false;
                else
                    currentToken.append(c);
                buildingToken = true;
            } else if (inDoubleQuotes) {
                if (c == '"')
                    inDoubleQuotes = false;
                else if (c == '\\') {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '"' || next == '\\' || next == '$' || next == '\n')
                            escaped = true;
                        else
                            currentToken.append(c);
                    } else
                        currentToken.append(c);
                } else
                    currentToken.append(c);
                buildingToken = true;
            } else {
                if (c == ' ') {
                    if (buildingToken) {
                        tokens.add(currentToken.toString());
                        currentToken.setLength(0);
                        buildingToken = false;
                    }
                } else if (c == '\'') {
                    inSingleQuotes = true;
                    buildingToken = true;
                } else if (c == '"') {
                    inDoubleQuotes = true;
                    buildingToken = true;
                } else if (c == '\\') {
                    escaped = true;
                    buildingToken = true;
                } else {
                    currentToken.append(c);
                    buildingToken = true;
                }
            }
        }
        if (buildingToken || currentToken.length() > 0 || input.endsWith("'") || input.endsWith("\"")) {
            tokens.add(currentToken.toString());
        }
        return tokens;
    }

    private static String getPathToCommand(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null)
            return null;
        for (String dir : pathEnv.split(":")) {
            File file = new File(dir, command);
            if (file.exists() && file.canExecute())
                return file.getAbsolutePath();
        }
        return null;
    }
}