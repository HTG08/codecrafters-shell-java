import java.io.File;
import java.io.PrintWriter;
import java.io.FileWriter;
import java.util.ArrayList;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.Completer;
import org.jline.reader.Candidate;
import org.jline.reader.LineReader.Option;
import java.util.List;

public class Main {

    private static String currentDirectory = System.getProperty("user.dir");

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

                        if (next == '"' || next == '\\' || next == '$' || next == '\n') {
                            current.append(next);
                        } else {
                            current.append(next);
                        }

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

        if (current.length() > 0)

        {
            args.add(current.toString());
        }

        return args;
    }

    public static void main(String[] args) throws Exception {

        Completer completer = (reader, line, candidates) -> {
            String word = line.word();

            if ("echo".startsWith(word)) {
                candidates.add(new Candidate(
                        "echo",
                        "echo",
                        null,
                        null,
                        null,
                        null,
                        true));
            }

            if ("exit".startsWith(word)) {
                candidates.add(new Candidate(
                        "exit",
                        "exit",
                        null,
                        null,
                        null,
                        null,
                        true));
            }
        };

        LineReader reader = LineReaderBuilder.builder()
                .completer(completer)
                .option(Option.AUTO_MENU, false)
                .build();

        while (true) {

            String input = reader.readLine("$ ");

            List<String> parts = parseCommand(input);

            if (parts.isEmpty()) {
                continue;
            }

            String command = parts.get(0);

            if (command.equals("exit")) {
                break;
            }

            else if (command.equals("echo")) {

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
                    } else if (token.equals("2>")) {

                        stderrFile = parts.get(i + 1);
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
            }

            else if (command.equals("cd")) {

                if (parts.size() < 2) {
                    continue;
                }

                String path = parts.get(1);

                if (path.equals("~")) {

                    currentDirectory = System.getenv("HOME");

                } else {

                    File dir = new File(path);

                    if (!dir.isAbsolute()) {
                        dir = new File(
                                currentDirectory,
                                path);
                    }

                    if (dir.exists() &&
                            dir.isDirectory()) {

                        currentDirectory = dir.getCanonicalPath();

                    } else {

                        System.out.println(
                                "cd: " +
                                        path +
                                        ": No such file or directory");
                    }
                }
            }

            else if (command.equals("type")) {

                if (parts.size() < 2) {
                    continue;
                }

                String target = parts.get(1);

                if (target.equals("echo")
                        || target.equals("exit")
                        || target.equals("type")
                        || target.equals("pwd")
                        || target.equals("cd")) {

                    System.out.println(
                            target +
                                    " is a shell builtin");

                } else {

                    String executable = findExecutable(target);

                    if (executable != null) {

                        System.out.println(
                                target +
                                        " is " +
                                        executable);

                    } else {

                        System.out.println(
                                target +
                                        ": not found");
                    }
                }
            }

            else {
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

                String executable = findExecutable(
                        commandParts.get(0));

                if (executable != null) {

                    ProcessBuilder pb = new ProcessBuilder(
                            commandParts);

                    pb.directory(
                            new File(currentDirectory));

                    if (stdoutFile != null) {

                        File file = new File(stdoutFile);

                        if (!file.isAbsolute()) {
                            file = new File(
                                    currentDirectory,
                                    stdoutFile);
                        }

                        pb.redirectOutput(
                                stdoutAppend
                                        ? ProcessBuilder.Redirect.appendTo(file)
                                        : ProcessBuilder.Redirect.to(file));
                    } else {

                        pb.redirectOutput(
                                ProcessBuilder.Redirect.INHERIT);
                    }

                    if (stderrFile != null) {

                        File file = new File(stderrFile);

                        if (!file.isAbsolute()) {
                            file = new File(
                                    currentDirectory,
                                    stderrFile);
                        }

                        pb.redirectError(
                                stderrAppend
                                        ? ProcessBuilder.Redirect.appendTo(file)
                                        : ProcessBuilder.Redirect.to(file));
                    } else {

                        pb.redirectError(
                                ProcessBuilder.Redirect.INHERIT);
                    }

                    Process process = pb.start();

                    process.waitFor();

                } else {

                    System.out.println(
                            commandParts.get(0)
                                    + ": command not found");
                }
            }
        }

    }
}