package io.github.icodejoo.lombokplus;

import com.sun.source.tree.LiteralTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TaskEvent;
import com.sun.source.util.TaskListener;
import com.sun.source.util.TreeScanner;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/** 在隔离 JVM 内用 JavaCompiler API 编译并返回完整诊断范围。 */
public final class JavacTestCompiler {
    /** 可选的测试参数，指定需要擦除起始位置的唯一字符串字面量。 */
    static final String NO_LITERAL_POSITION = "lombokplus.noLiteralPosition";

    /** 禁止实例化编译工具。 */
    private JavacTestCompiler() {}

    /** 接收类路径、输出目录、诊断文件和源码路径。 */
    public static void main(String[] args) throws Exception {
        String classpath = args[0];
        var options = List.of("-classpath", classpath, "-processorpath", classpath, "-d", args[1]);
        var files = Arrays.stream(args, 3, args.length).map(Path::of).toList();
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8);
             var output = new DataOutputStream(Files.newOutputStream(Path.of(args[2])))) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics, options, null,
                    manager.getJavaFileObjectsFromPaths(files));
            String literal = System.getProperty(NO_LITERAL_POSITION);
            if (literal != null) removeLiteralPosition(task, literal);
            boolean success = task.call();
            output.writeBoolean(success);
            var errors = diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
            output.writeInt(errors.size());
            for (var error : errors) {
                int start = Math.toIntExact(error.getStartPosition());
                String prefix = error.getSource().getCharContent(true).subSequence(0, start).toString();
                output.writeLong(prefix.chars().filter(c -> c == '\n').count() + 1);
                output.writeLong(start - prefix.lastIndexOf('\n'));
                output.writeLong(error.getEndPosition() - error.getStartPosition());
                output.writeUTF(error.getMessage(Locale.ROOT));
            }
            output.writeUTF(diagnostics.getDiagnostics().toString());
        }
    }

    /** 在解析后给指定的字面量设置 NOPOS，复现合成节点没有源码起始位置的情况。 */
    private static void removeLiteralPosition(JavacTask task, String value) {
        task.addTaskListener(new TaskListener() {
            /** 修改真实编译树，确保后续由 Lombok handler 处理缺少位置的注解参数。 */
            @Override public void finished(TaskEvent event) {
                if (event.getKind() != TaskEvent.Kind.PARSE) return;
                var scanner = new TreeScanner<Void, Void>() {
                    /** 被擦除位置的字面量数，用于确认测试确实修改了目标节点。 */
                    private int matches;

                    /** javac 内部字段仅由本用例通过显式模块导出访问。 */
                    @Override public Void visitLiteral(LiteralTree literal, Void unused) {
                        if (value.equals(literal.getValue())) {
                            try {
                                literal.getClass().getField("pos").setInt(literal, (int) Diagnostic.NOPOS);
                            } catch (ReflectiveOperationException failure) {
                                throw new AssertionError("无法擦除 javac 字面量的起始位置", failure);
                            }
                            matches++;
                        }
                        return null;
                    }
                };
                scanner.scan(event.getCompilationUnit(), null);
                if (scanner.matches != 1) throw new AssertionError("源码必须恰有一个待擦除位置的字面量");
            }
        });
    }
}
