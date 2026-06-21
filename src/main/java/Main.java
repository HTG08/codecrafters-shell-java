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
    private static final java.util.Map<String, String> shellVariables = new java.util.HashMap<>();
    private static final List<String> commandHistory = new ArrayList<>();
    private static int lastAppendedIndex = 0; // Tracks what has already been written out via history -a
    private static LineReader reader; // Elevated to static so executeSingleCommandLine can interact with history

    private static String lastWordChecked = null;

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
            }

            // Fallback to local files/directory completion
            if (isCompletingArguments && matches.isEmpty()) {
                try {
                    String searchPath = word;
                    String dirStr = ".";
                    String prefix = searchPath;

                    if (searchPath.contains("/")) {
                        int lastSlash = searchPath.lastIndexOf("/");
                        dirStr = searchPath.substring(0, lastSlash + 1);
                        prefix = searchPath.substring(lastSlash + 1);
                    }

                    File dir = new File(System.getProperty("user.dir"), dirStr);
                    if (dir.exists() && dir.isDirectory()) {
                        File[] files = dir.listFiles();
                        if (files != null) {
                            for (File f : files) {
                                if (f.getName().startsWith(prefix)) {
                                    String relativeMatch = dirStr.equals(".") ? f.getName() : dirStr + f.getName();
                                    if (f.isDirectory()) {
                                        relativeMatch += "/";
                                    }
                                    matches.add(relativeMatch);
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                }
            }

            if (isCompletingCommand) {
                List<String> builtins = List.of("echo", "exit", "pwd", "cd", "type", "complete", "jobs", "history",
                        "declare");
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
                reader1.callWidget(LineReader.BEEP);
                lastWordChecked = null;
            } else if (matches.size() > 1) {
                String lcp = findLongestCommonPrefix(matches);
                if (lcp.length() > word.length()) {
                    candidates.add(new Candidate(lcp, lcp, null, null, null, null, false));
                    lastWordChecked = null;
                } else {
                    if (lastWordChecked != null && lastWordChecked.equals(word)) {
                        System.out.println();
                        System.out.println(String.join("  ", matches));
                        reader1.callWidget(LineReader.REDRAW_LINE);
                        lastWordChecked = null;
                    } else {
                        reader1.callWidget(LineReader.BEEP);
                        lastWordChecked = word;
                    }
                }
            } else {
                for (String match : matches) {
                    boolean shouldAppendSpace = !match.endsWith("/");
                    String suffixStr = shouldAppendSpace ? " " : null;
                    candidates.add(new Candidate(match, match, null, null, suffixStr, null, shouldAppendSpace));
                }
                lastWordChecked = null;
            }
        };

        org.jline.reader.impl.DefaultParser parser = new org.jline.reader.impl.DefaultParser();
        parser.setEscapeChars(new char[0]);

        reader = LineReaderBuilder.builder()
                .completer(completer)
                .parser(parser)
                .option(Option.AUTO_MENU, false)
                .build();

        // Load history from HISTFILE on startup if defined
        String histFileEnv = System.getenv("HISTFILE");
        if (histFileEnv != null && !histFileEnv.trim().isEmpty()) {
            try {
                Path histPath = Paths.get(System.getProperty("user.dir")).resolve(histFileEnv).normalize();
                File file = histPath.toFile();
                if (file.exists() && file.isFile()) {
                    List<String> lines = Files.readAllLines(histPath);
                    for (String line : lines) {
                        if (!line.trim().isEmpty()) {
                            commandHistory.add(line);
                            if (reader != null) {
                                reader.getHistory().add(line);
                            }
                        }
                    }
                    lastAppendedIndex = commandHistory.size();
                }
            } catch (Exception e) {
            }
        }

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

            String trimmedInput = input.trim();
            if (trimmedInput.isEmpty())
                continue;

            commandHistory.add(input);
            reader.getHistory().add(input);

            executeSingleCommandLine(input);
        }

        // Catch loop breaks (Ctrl+D / EOF)
        writeHistoryToHistfile();
    }

    private static void executeSingleCommandLine(String input) throws Exception {
        List<String> parts = parseArguments(input);
        if (parts.isEmpty())
            return;

        // Perform embedded $VAR Parameter Expansion on all tokens
        for (int i = 0; i < parts.size(); i++) {
            String part = parts.get(i);
            while (part.contains("$")) {
                int dollarIdx = part.indexOf("$");
                if (dollarIdx == part.length() - 1) {
                    break;
                }

                int endIdx = dollarIdx + 1;
                while (endIdx < part.length()) {
                    char c = part.charAt(endIdx);
                    if (endIdx == dollarIdx + 1) {
                        if (!Character.isLetter(c) && c != '_') {
                            break;
                        }
                    } else {
                        if (!Character.isLetterOrDigit(c) && c != '_') {
                            break;
                        }
                    }
                    endIdx++;
                }

                if (endIdx > dollarIdx + 1) {
                    String varName = part.substring(dollarIdx + 1, endIdx);
                    String expandedValue = shellVariables.getOrDefault(varName, "");
                    part = part.substring(0, dollarIdx) + expandedValue + part.substring(endIdx);
                } else {
                    break;
                }
            }
            parts.set(i, part);
        }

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
                writeHistoryToHistfile();
                System.exit(0);
            } else if (command.equals("declare")) {
                if (commandArgs.size() >= 3 && commandArgs.get(1).equals("-p")) {
                    String varName = commandArgs.get(2);
                    if (shellVariables.containsKey(varName)) {
                        System.out.println("declare -- " + varName + "=\"" + shellVariables.get(varName) + "\"");
                    } else {
                        System.err.println("declare: " + varName + ": not found");
                    }
                } else if (commandArgs.size() >= 2) {
                    String assignment = commandArgs.get(1);
                    if (assignment.contains("=")) {
                        int eqIdx = assignment.indexOf("=");
                        String name = assignment.substring(0, eqIdx);
                        String value = assignment.substring(eqIdx + 1);

                        if (name.matches("^[a-zA-Z_][a-zA-Z0-9_]*$")) {
                            shellVariables.put(name, value);
                        } else {
                            System.err.println("declare: `" + assignment + "': not a valid identifier");
                        }
                    }
                }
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
                    if (List.of("echo", "exit", "type", "pwd", "cd", "jobs", "complete", "history", "declare")
                            .contains(targetCommand)) {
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
            } else if (command.equals("history")) {
                if (commandArgs.size() > 1 && commandArgs.get(1).equals("-r")) {
                    if (commandArgs.size() > 2) {
                        String filePath = commandArgs.get(2);
                        try {
                            Path workingDir = Paths.get(System.getProperty("user.dir"));
                            Path finalPath = workingDir.resolve(filePath).normalize();
                            File file = finalPath.toFile();

                            if (file.exists() && file.isFile()) {
                                java.util.List<String> lines = Files.readAllLines(finalPath);
                                for (String line : lines) {
                                    if (!line.trim().isEmpty()) {
                                        commandHistory.add(line);
                                        if (reader != null) {
                                            reader.getHistory().add(line);
                                        }
                                    }
                                }
                                lastAppendedIndex = commandHistory.size();
                            }
                        } catch (Exception e) {
                        }
                    }
                } else if (commandArgs.size() > 1 && commandArgs.get(1).equals("-w")) {
                    if (commandArgs.size() > 2) {
                        String filePath = commandArgs.get(2);
                        try {
                            Path workingDir = Paths.get(System.getProperty("user.dir"));
                            Path finalPath = workingDir.resolve(filePath).normalize();

                            File parentFile = finalPath.toFile().getParentFile();
                            if (parentFile != null) {
                                parentFile.mkdirs();
                            }

                            Files.write(finalPath, commandHistory);
                        } catch (Exception e) {
                        }
                    }
                } else if (commandArgs.size() > 1 && commandArgs.get(1).equals("-a")) {
                    if (commandArgs.size() > 2) {
                        String filePath = commandArgs.get(2);
                        try {
                            Path workingDir = Paths.get(System.getProperty("user.dir"));
                            Path finalPath = workingDir.resolve(filePath).normalize();

                            File parentFile = finalPath.toFile().getParentFile();
                            if (parentFile != null) {
                                parentFile.mkdirs();
                            }

                            List<String> newLinesToAppend = new ArrayList<>();
                            for (int i = lastAppendedIndex; i < commandHistory.size(); i++) {
                                newLinesToAppend.add(commandHistory.get(i));
                            }

                            if (!newLinesToAppend.isEmpty()) {
                                Files.write(
                                        finalPath,
                                        newLinesToAppend,
                                        java.nio.file.StandardOpenOption.CREATE,
                                        java.nio.file.StandardOpenOption.APPEND);
                            }

                            lastAppendedIndex = commandHistory.size();
                        } catch (Exception e) {
                        }
                    }
                } else {
                    int startIdx = 0;
                    if (commandArgs.size() > 1) {
                        try {
                            int limit = Integer.parseInt(commandArgs.get(1));
                            startIdx = Math.max(0, commandHistory.size() - limit);
                        } catch (NumberFormatException e) {
                        }
                    }
                    for (int i = startIdx; i < commandHistory.size(); i++) {
                        System.out.printf("%5d  %s%n", (i + 1), commandHistory.get(i));
                    }
                }
            } else if (command.equals("jobs")) {
                List<BackgroundJob> doneInJobs = new ArrayList<>();
                for (int i = 0; i < activeJobs.size(); i++) {
                    BackgroundJob job = activeJobs.get(i);

                    boolean alive = job.process.isAlive();
                    String statusStr = alive ? "Running" : "Done";
                    String paddedStatus = String.format("%-24s", statusStr);
                    char statusChar = (i == activeJobs.size() - 1) ? '+' : ((i == activeJobs.size() - 2) ? '-' : ' ');

                    if (!alive) {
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

    private static void handlePipeline(List<String> parts) {
        List<ProcessBuilder> builders = new ArrayList<>();
        List<String> currentCmdArgs = new ArrayList<>();
        for (String token : parts) {
            if (token.equals("|")) {
                if (!currentCmdArgs.isEmpty()) {
                    builders.add(createPipelineProcessBuilder(currentCmdArgs));
                    currentCmdArgs.clear();
                }
            } else {
                currentCmdArgs.add(token);
            }
        }
        if (!currentCmdArgs.isEmpty())
            builders.add(createPipelineProcessBuilder(currentCmdArgs));
        if (builders.isEmpty())
            return;

        try {
            builders.get(0).redirectInput(ProcessBuilder.Redirect.INHERIT);
            builders.get(builders.size() - 1).redirectOutput(ProcessBuilder.Redirect.INHERIT);

            for (int i = 0; i < builders.size(); i++) {
                builders.get(i).redirectError(ProcessBuilder.Redirect.INHERIT);
            }

            List<Process> pipelineProcesses = ProcessBuilder.startPipeline(builders);
            pipelineProcesses.get(pipelineProcesses.size() - 1).waitFor();
        } catch (Exception e) {
            System.out.println("Pipeline execution error");
        }
    }

    private static ProcessBuilder createPipelineProcessBuilder(List<String> cmdArgs) {
        String baseCmd = cmdArgs.get(0);
        List<String> finalExecutionList = new ArrayList<>();
        if (List.of("echo", "type", "pwd", "cd", "jobs", "history").contains(baseCmd)) {
            finalExecutionList.add("./your_program.sh");
            finalExecutionList.add("-c");
            finalExecutionList.add(String.join(" ", cmdArgs));
        } else {
            String realPath = getPathToCommand(baseCmd);
            finalExecutionList.add(realPath != null ? realPath : baseCmd);
            for (int i = 1; i < cmdArgs.size(); i++)
                finalExecutionList.add(cmdArgs.get(i));
        }
        ProcessBuilder pb = new ProcessBuilder(finalExecutionList);
        pb.directory(new File(System.getProperty("user.dir")));
        return pb;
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

    private static void writeHistoryToHistfile() {
        String histFileEnv = System.getenv("HISTFILE");
        if (histFileEnv != null && !histFileEnv.trim().isEmpty()) {
            try {
                Path histPath = Paths.get(System.getProperty("user.dir")).resolve(histFileEnv).normalize();
                File parentFile = histPath.toFile().getParentFile();
                if (parentFile != null) {
                    parentFile.mkdirs();
                }

                List<String> newLinesToAppend = new ArrayList<>();
                for (int i = lastAppendedIndex; i < commandHistory.size(); i++) {
                    newLinesToAppend.add(commandHistory.get(i));
                }

                if (!newLinesToAppend.isEmpty()) {
                    Files.write(
                            histPath,
                            newLinesToAppend,
                            java.nio.file.StandardOpenOption.CREATE,
                            java.nio.file.StandardOpenOption.APPEND);
                }
                lastAppendedIndex = commandHistory.size();
            } catch (Exception e) {
            }
        }
    }
}