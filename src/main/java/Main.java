import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintWriter;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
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
    private static java.util.Map<String, String> completionRegistry = new java.util.HashMap<>();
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
                if (i == totalJobs - 1)
                    marker = "+";
                else if (i == totalJobs - 2)
                    marker = "-";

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

    private static boolean isBuiltin(String cmd) {
        return List.of("echo", "exit", "pwd", "cd", "type", "complete", "jobs").contains(cmd);
    }

    private static void executeBuiltin(List<String> parts, PrintStream outStream) {
        String command = parts.get(0).trim();
        if (command.equals("echo")) {
            List<String> echoArgs = new ArrayList<>();
            for (int i = 1; i < parts.size(); i++) {
                String token = parts.get(i);
                if (token.equals(">") || token.equals("1>") || token.equals(">>") || token.equals("1>>")
                        || token.equals("2>") || token.equals("2>>")) {
                    i++;
                } else {
                    echoArgs.add(token);
                }
            }
            outStream.println(String.join(" ", echoArgs));
        } else if (command.equals("pwd")) {
            outStream.println(currentDirectory);
        } else if (command.equals("type")) {
            if (parts.size() < 2)
                return;
            String target = parts.get(1).trim();
            if (isBuiltin(target)) {
                outStream.println(target + " is a shell builtin");
            } else {
                String executable = findExecutable(target);
                if (executable != null) {
                    outStream.println(target + " is " + executable);
                } else {
                    outStream.println(target + ": not found");
                }
            }
        } else if (command.equals("jobs")) {
            PrintStream origOut = System.out;
            System.setOut(outStream);
            reapCompletedJobs(true);
            System.setOut(origOut);
        }
    }

    private static org.jline.reader.impl.DefaultParser createParser() {
        org.jline.reader.impl.DefaultParser parser = new org.jline.reader.impl.DefaultParser();
        parser.setEscapeChars(new char[0]);
        return parser;
    }

    private static String findExecutable(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null)
            return null;
        String[] paths = pathEnv.split(File.pathSeparator);
        for (String dir : paths) {
            File file = new File(dir, command);
            if (file.exists() && file.isFile() && file.canExecute()) {
                return file.getAbsolutePath();
            }
        }
        return null;
    }

    private static List<String> parseCommand(String input) {
        List<String> args = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuotes = false, inDoubleQuotes = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (inSingleQuotes) {
                if (c == '\'')
                    inSingleQuotes = false;
                else
                    current.append(c);
            } else if (inDoubleQuotes) {
                if (c == '\\') {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '"' || next == '\\' || next == '$') {
                            current.append(next);
                            i++;
                        } else
                            current.append('\\');
                    } else
                        current.append('\\');
                } else if (c == '"')
                    inDoubleQuotes = false;
                else
                    current.append(c);
            } else {
                if (c == '\\') {
                    if (i + 1 < input.length()) {
                        current.append(input.charAt(i + 1));
                        i++;
                    }
                } else if (c == '\'')
                    inSingleQuotes = true;
                else if (c == '"')
                    inDoubleQuotes = true;
                else if (Character.isWhitespace(c)) {
                    if (current.length() > 0) {
                        args.add(current.toString());
                        current.setLength(0);
                    }
                } else
                    current.append(c);
            }
        }
        if (current.length() > 0)
            args.add(current.toString());
        return args;
    }

    public static void main(String[] args) throws Exception {
        if (args.length >= 2 && args[0].equals("-c")) {
            List<String> parts = parseCommand(args[1]);
            if (!parts.isEmpty() && isBuiltin(parts.get(0))) {
                executeBuiltin(parts, System.out);
                System.exit(0);
            }
        }

        Completer completer = (reader1, line, candidates) -> {
            String word = line.word();
            java.util.Set<String> matches = new java.util.TreeSet<>();
            List<String> words = line.words();

            // Determine the first word (command name) if available
            String firstWord = words.isEmpty() ? "" : words.get(0);
            boolean isCompletingCommand = words.size() <= 1 && !word.isEmpty();
            boolean isCompletingArguments = words.size() > 1 || (words.size() == 1 && word.isEmpty());

            // Check if we have a custom completer for this command
            boolean hasCustomCompleter = !firstWord.isEmpty() && completionRegistry.containsKey(firstWord);

            if (hasCustomCompleter && isCompletingArguments) {
                // Use the custom completer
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

                    ProcessBuilder pb = new ProcessBuilder(processArgs).directory(new File(currentDirectory));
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
                // Completing a command name - check builtins and PATH executables
                List<String> builtins = List.of("echo", "exit", "pwd", "cd", "type", "complete", "jobs");
                for (String b : builtins) {
                    if (b.startsWith(word))
                        matches.add(b);
                }
                String pathEnv = System.getenv("PATH");
                if (pathEnv != null) {
                    for (String dirPath : pathEnv.split(File.pathSeparator)) {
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
            } else if (isCompletingArguments && isBuiltin(firstWord)) {
                // Only do file completion for builtin commands without custom completers
                String targetDirPath = currentDirectory;
                String prefix = word;
                if (word.contains("/")) {
                    int lastSlashIdx = word.lastIndexOf('/');
                    String nestedDir = word.substring(0, lastSlashIdx + 1);
                    prefix = word.substring(lastSlashIdx + 1);
                    targetDirPath = new File(currentDirectory, nestedDir).getAbsolutePath();
                }
                File dir = new File(targetDirPath);
                if (dir.exists() && dir.isDirectory()) {
                    File[] files = dir.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.getName().startsWith(prefix)) {
                                String contextPrefix = word.contains("/")
                                        ? word.substring(0, word.lastIndexOf('/') + 1)
                                        : "";
                                matches.add(contextPrefix + f.getName() + (f.isDirectory() ? "/" : ""));
                            }
                        }
                    }
                }
            }

            // CRITICAL CHANGE HERE:
            // If there's an ambiguous match (size > 1) for a custom handler or no match at
            // all, ring the bell!
            if (matches.isEmpty() || (hasCustomCompleter && matches.size() > 1)) {
                System.err.print("\u0007");
                System.err.flush();
            } else {
                for (String match : matches) {
                    boolean shouldAppendSpace = !match.endsWith("/");
                    candidates.add(new Candidate(match, match, null, null, null, null, shouldAppendSpace));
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
            if (parts.isEmpty())
                continue;

            String command = parts.get(0).trim();

            if (command.equals("exit")) {
                break;
            } else if (command.equals("cd")) {
                if (parts.size() < 2)
                    continue;
                String path = parts.get(1);
                if (path.equals("~"))
                    currentDirectory = System.getenv("HOME");
                else {
                    File dir = new File(path);
                    if (!dir.isAbsolute())
                        dir = new File(currentDirectory, path);
                    if (dir.exists() && dir.isDirectory())
                        currentDirectory = dir.getCanonicalPath();
                    else
                        System.out.println("cd: " + path + ": No such file or directory");
                }
            } else if (command.equals("complete")) {
                if (parts.size() >= 3 && parts.get(1).equals("-p")) {
                    String targetCommand = parts.get(2);
                    if (completionRegistry.containsKey(targetCommand)) {
                        System.out.println(
                                "complete -C '" + completionRegistry.get(targetCommand) + "' " + targetCommand);
                    } else
                        System.out.println("complete: " + targetCommand + ": no completion specification");
                } else if (parts.size() >= 4 && parts.get(1).equals("-C")) {
                    completionRegistry.put(parts.get(3), parts.get(2));
                } else if (parts.size() >= 3 && parts.get(1).equals("-r")) {
                    completionRegistry.remove(parts.get(2));
                }
            } else {
                boolean isBackgroundJob = !parts.isEmpty() && parts.get(parts.size() - 1).equals("&");
                if (isBackgroundJob)
                    parts.remove(parts.size() - 1);
                if (parts.isEmpty())
                    continue;

                int pipeIndex = parts.indexOf("|");

                if (pipeIndex != -1) {
                    List<String> leftParts = new ArrayList<>(parts.subList(0, pipeIndex));
                    List<String> rightParts = new ArrayList<>(parts.subList(pipeIndex + 1, parts.size()));

                    if (isBuiltin(leftParts.get(0)) || isBuiltin(rightParts.get(0))) {
                        byte[] pipelineBuffer;
                        if (isBuiltin(leftParts.get(0))) {
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            PrintStream ps = new PrintStream(baos);
                            executeBuiltin(leftParts, ps);
                            ps.flush();
                            pipelineBuffer = baos.toByteArray();
                        } else {
                            String leftExec = findExecutable(leftParts.get(0));
                            if (leftExec == null) {
                                System.out.println(leftParts.get(0) + ": command not found");
                                continue;
                            }
                            ProcessBuilder pbLeft = new ProcessBuilder(leftParts).directory(new File(currentDirectory));
                            pbLeft.redirectInput(ProcessBuilder.Redirect.INHERIT);
                            pbLeft.redirectError(ProcessBuilder.Redirect.INHERIT);
                            Process pLeft = pbLeft.start();

                            InputStream is = pLeft.getInputStream();
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            byte[] block = new byte[4096];
                            int read;
                            while ((read = is.read(block)) != -1) {
                                baos.write(block, 0, read);
                            }
                            pLeft.waitFor();
                            pipelineBuffer = baos.toByteArray();
                        }

                        if (isBuiltin(rightParts.get(0))) {
                            executeBuiltin(rightParts, System.out);
                        } else {
                            String rightExec = findExecutable(rightParts.get(0));
                            if (rightExec == null) {
                                System.out.println(rightParts.get(0) + ": command not found");
                                continue;
                            }
                            ProcessBuilder pbRight = new ProcessBuilder(rightParts)
                                    .directory(new File(currentDirectory));
                            pbRight.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                            pbRight.redirectError(ProcessBuilder.Redirect.INHERIT);
                            Process pRight = pbRight.start();

                            try (OutputStream os = pRight.getOutputStream()) {
                                os.write(pipelineBuffer);
                                os.flush();
                            }

                            if (isBackgroundJob) {
                                int currentAssignedJobNumber = 1;
                                if (!backgroundJobs.isEmpty()) {
                                    int highestNum = 0;
                                    for (Job existingJob : backgroundJobs) {
                                        if (existingJob.jobNumber > highestNum)
                                            highestNum = existingJob.jobNumber;
                                    }
                                    currentAssignedJobNumber = highestNum + 1;
                                }
                                System.out.println("[" + currentAssignedJobNumber + "] " + pRight.pid());
                                String commandStr = String.join(" ", parts) + " &";
                                backgroundJobs.add(
                                        new Job(currentAssignedJobNumber, pRight.pid(), commandStr, "Running", pRight));
                            } else {
                                pRight.waitFor();
                            }
                        }
                    } else {
                        String leftExec = findExecutable(leftParts.get(0));
                        String rightExec = findExecutable(rightParts.get(0));

                        if (leftExec == null || rightExec == null) {
                            if (leftExec == null)
                                System.out.println(leftParts.get(0) + ": command not found");
                            else
                                System.out.println(rightParts.get(0) + ": command not found");
                            continue;
                        }

                        ProcessBuilder pbLeft = new ProcessBuilder(leftParts).directory(new File(currentDirectory));
                        ProcessBuilder pbRight = new ProcessBuilder(rightParts).directory(new File(currentDirectory));

                        pbLeft.redirectInput(ProcessBuilder.Redirect.INHERIT);
                        pbLeft.redirectError(ProcessBuilder.Redirect.INHERIT);
                        pbRight.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        pbRight.redirectError(ProcessBuilder.Redirect.INHERIT);

                        pbLeft.redirectOutput(ProcessBuilder.Redirect.PIPE);
                        pbRight.redirectInput(ProcessBuilder.Redirect.PIPE);

                        Process pLeft = pbLeft.start();
                        Process pRight = pbRight.start();

                        Thread pipeBridge = new Thread(() -> {
                            try (InputStream is = pLeft.getInputStream();
                                    OutputStream os = pRight.getOutputStream()) {
                                byte[] buffer = new byte[4096];
                                int bytesRead;
                                while ((bytesRead = is.read(buffer)) != -1) {
                                    os.write(buffer, 0, bytesRead);
                                    os.flush();
                                }
                            } catch (Exception e) {
                            }
                        });
                        pipeBridge.setDaemon(true);
                        pipeBridge.start();

                        if (isBackgroundJob) {
                            int currentAssignedJobNumber = 1;
                            if (!backgroundJobs.isEmpty()) {
                                int highestNum = 0;
                                for (Job existingJob : backgroundJobs) {
                                    if (existingJob.jobNumber > highestNum)
                                        highestNum = existingJob.jobNumber;
                                }
                                currentAssignedJobNumber = highestNum + 1;
                            }
                            System.out.println("[" + currentAssignedJobNumber + "] " + pRight.pid());
                            String commandStr = String.join(" ", parts) + " &";
                            backgroundJobs.add(
                                    new Job(currentAssignedJobNumber, pRight.pid(), commandStr, "Running", pRight));
                        } else {
                            pRight.waitFor();
                            pLeft.destroyForcibly();
                        }
                    }
                } else {
                    if (isBuiltin(command)) {
                        executeBuiltin(parts, System.out);
                    } else {
                        List<String> commandParts = new ArrayList<>();
                        String stdoutFile = null, stderrFile = null;
                        boolean stdoutAppend = false, stderrAppend = false;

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
                            } else
                                commandParts.add(token);
                        }

                        String executable = findExecutable(commandParts.get(0));
                        if (executable != null) {
                            ProcessBuilder pb = new ProcessBuilder(commandParts).directory(new File(currentDirectory));
                            if (stdoutFile != null) {
                                File file = new File(stdoutFile).isAbsolute() ? new File(stdoutFile)
                                        : new File(currentDirectory, stdoutFile);
                                pb.redirectOutput(stdoutAppend ? ProcessBuilder.Redirect.appendTo(file)
                                        : ProcessBuilder.Redirect.to(file));
                            } else
                                pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);

                            if (stderrFile != null) {
                                File file = new File(stderrFile).isAbsolute() ? new File(stderrFile)
                                        : new File(currentDirectory, stderrFile);
                                pb.redirectError(stderrAppend ? ProcessBuilder.Redirect.appendTo(file)
                                        : ProcessBuilder.Redirect.to(file));
                            } else
                                pb.redirectError(ProcessBuilder.Redirect.INHERIT);

                            Process process = pb.start();

                            if (isBackgroundJob) {
                                int currentAssignedJobNumber = 1;
                                if (!backgroundJobs.isEmpty()) {
                                    int highestNum = 0;
                                    for (Job existingJob : backgroundJobs) {
                                        if (existingJob.jobNumber > highestNum)
                                            highestNum = existingJob.jobNumber;
                                    }
                                    currentAssignedJobNumber = highestNum + 1;
                                }
                                System.out.println("[" + currentAssignedJobNumber + "] " + process.pid());
                                String commandStr = String.join(" ", commandParts) + " &";
                                backgroundJobs.add(new Job(currentAssignedJobNumber, process.pid(), commandStr,
                                        "Running", process));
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
}
