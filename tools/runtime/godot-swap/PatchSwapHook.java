import java.nio.file.Files;
import java.nio.file.Path;
import jdk.internal.org.objectweb.asm.ClassReader;
import jdk.internal.org.objectweb.asm.ClassVisitor;
import jdk.internal.org.objectweb.asm.ClassWriter;
import jdk.internal.org.objectweb.asm.MethodVisitor;
import static jdk.internal.org.objectweb.asm.Opcodes.*;

// The Java half of the source-built engine's OpenGL frame pacing: it registers
// GodotLib.sts2AfterSwap as it starts and expects a call after every buffer
// swap, with the swap's status. Vulkan does not use it.
//
//   GLThread.guardedRun: status = swap(); GodotLib.sts2AfterSwap(status);
//
// From Sts2MobileLauncher's PatchGodotSwap.java (MIT), without its performance
// recorder. Usage: PatchSwapHook GodotLib.class GLSurfaceView$GLThread.class
public final class PatchSwapHook {
    private static final String LIB = "org/godotengine/godot/GodotLib";
    private static final String VIEW = "org/godotengine/godot/gl/GLSurfaceView";
    private static final String HOOK = "sts2AfterSwap";

    public static void main(String[] args) throws Exception {
        declareHook(Path.of(args[0]));
        callHook(Path.of(args[1]));
    }

    private static void declareHook(Path file) throws Exception {
        ClassReader in = read(file, LIB);
        ClassWriter out = new ClassWriter(in, 0);
        in.accept(out, 0);
        out.visitMethod(ACC_PUBLIC | ACC_STATIC | ACC_NATIVE, HOOK, "(I)V", null, null).visitEnd();
        Files.write(file, out.toByteArray());
    }

    private static void callHook(Path file) throws Exception {
        ClassReader in = read(file, VIEW + "$GLThread");
        ClassWriter out = new ClassWriter(in, ClassWriter.COMPUTE_MAXS);
        in.accept(new ClassVisitor(ASM8, out) {
            private int swaps;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sign, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sign, exceptions);
                if (!name.equals("guardedRun") || !desc.equals("()V")) {
                    return mv;
                }
                return new MethodVisitor(ASM8, mv) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String type, boolean itf) {
                        super.visitMethodInsn(opcode, owner, method, type, itf);
                        if (!(VIEW + "$EglHelper").equals(owner) || !method.equals("swap") || !type.equals("()I")) {
                            return;
                        }
                        // The status stays on the stack for the caller.
                        swaps++;
                        mv.visitInsn(DUP);
                        mv.visitMethodInsn(INVOKESTATIC, LIB, HOOK, "(I)V", false);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (swaps != 1) {
                    throw new IllegalStateException("expected one buffer swap, found " + swaps);
                }
                super.visitEnd();
            }
        }, 0);
        Files.write(file, out.toByteArray());
    }

    private static ClassReader read(Path file, String name) throws Exception {
        ClassReader in = new ClassReader(Files.readAllBytes(file));
        if (!name.equals(in.getClassName())) {
            throw new IllegalArgumentException(file + " is " + in.getClassName() + ", not " + name);
        }
        return in;
    }
}
