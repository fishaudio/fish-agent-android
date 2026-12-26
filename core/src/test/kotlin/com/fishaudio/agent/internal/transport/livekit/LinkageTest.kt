package com.fishaudio.agent.internal.transport.livekit

import org.junit.Assert.assertEquals
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

class LinkageTest {
    private val pkg = "com.fishaudio.agent.internal.transport.livekit"
    private val user = "$pkg.CompiledAgainstLibrary"

    @Test
    fun `nothing is wrong with the library the classes were compiled against`() {
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun `the library's classes a class uses are listed`() {
        val used = userClasses().flatMap { linkage().libraryClassesUsedBy(it) }.toSet()
        assertEquals(setOf("Library", "LibraryFunctions", "LibraryListener", "LibrarySink").map { "$pkg.$it".replace('.', '/') }.toSet(), used)
    }

    @Test
    fun `a class that is gone`() {
        assertEquals(listOf("$pkg.Library: no such class, used by $user"), problems("Library" to null))
    }

    @Test
    fun `a method that is gone`() {
        val changed = rewritten("Library") { without(it, "method") }
        assertEquals(listOf("$pkg.Library.method(int): int: no such method, used by $user"), problems(changed))
    }

    @Test
    fun `a method is found in what the class extends, and missed when it is gone from there`() {
        val changed = rewritten("LibraryBase") { without(it, "inherited") }
        assertEquals(listOf("$pkg.Library.inherited(): void: no such method, used by $user"), problems(changed))
    }

    @Test
    fun `a field that is gone`() {
        val changed = rewritten("Library") { without(it, "field") }
        assertEquals(listOf("$pkg.Library.field: int: no such field, used by $user"), problems(changed))
    }

    @Test
    fun `a method that is no longer static`() {
        val changed = rewritten("LibraryFunctions") { withAccess(it, "libraryHelper") { access -> access and Opcodes.ACC_STATIC.inv() } }
        assertEquals(listOf("$pkg.LibraryFunctions.libraryHelper(): void: the method is no longer static, used by $user"), problems(changed))
    }

    @Test
    fun `a method that is static now`() {
        val changed = rewritten("Library") { withAccess(it, "method") { access -> access or Opcodes.ACC_STATIC } }
        assertEquals(listOf("$pkg.Library.method(int): int: the method is static now, used by $user"), problems(changed))
    }

    @Test
    fun `a class that became an interface`() {
        val changed = rewritten("Library") { asInterface(it) }
        val expected = listOf("inherited(): void", "method(int): int").map { "$pkg.Library.$it: $pkg.Library is an interface now, used by $user" }
        assertEquals(expected, problems(changed))
    }

    @Test
    fun `an interface with a new method that the class implementing it does not have`() {
        val changed = rewritten("LibraryListener") { withMethod(it, "onMore", Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT) }
        assertEquals(listOf("$pkg.LibraryListener.onMore(): void: not implemented by $user\$listener\$1"), problems(changed))
    }

    @Test
    fun `an interface with a new method that a lambda does not have`() {
        val changed = rewritten("LibrarySink") { withMethod(it, "onMore", Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT) }
        assertEquals(listOf("$pkg.LibrarySink.onMore(): void: not implemented by a lambda in $user, which has only onData"), problems(changed))
    }

    @Test
    fun `an interface whose method has another name now, for a lambda`() {
        val changed = rewritten("LibrarySink") { renamed(it, "onData", "onFrame") }
        assertEquals(listOf("$pkg.LibrarySink.onFrame(int): void: not implemented by a lambda in $user, which has only onData"), problems(changed))
    }

    @Test
    fun `a new method with a default is no problem`() {
        val added = { visitor: ClassVisitor -> withMethod(visitor, "onMore", Opcodes.ACC_PUBLIC) }
        assertEquals(emptyList<String>(), problems(rewritten("LibraryListener", added)))
        assertEquals(emptyList<String>(), problems(rewritten("LibrarySink", added)))
    }

    @Test
    fun `what is outside the library is not looked at`() {
        val linkage = Linkage(classBytes = { name -> bytes(name).takeUnless { name.endsWith("/Library") } }, inLibrary = { false })
        assertEquals(emptyList<String>(), userClasses().flatMap { linkage.problems(it) })
    }

    /**
     * What is wrong for [CompiledAgainstLibrary] when a class of the library
     * is [changed]: it has other bytes, or with null it is gone.
     */
    private fun problems(vararg changed: Pair<String, ByteArray?>): List<String> {
        val linkage = linkage(*changed)
        return userClasses().flatMap { linkage.problems(it) }
    }

    private fun linkage(vararg changed: Pair<String, ByteArray?>): Linkage {
        val overrides = changed.associate { (name, bytes) -> "$pkg.$name".replace('.', '/') to bytes }
        return Linkage(
            classBytes = { name -> if (name in overrides) overrides[name] else bytes(name) },
            inLibrary = { it.substringAfterLast('/').startsWith("Library") },
        )
    }

    /** [CompiledAgainstLibrary] and the class the compiler made for the object inside it. */
    private fun userClasses(): List<ByteArray> = listOf(user, "$user\$listener\$1").map(::bytes)

    private fun bytes(name: String): ByteArray {
        val resource = name.replace('.', '/') + ".class"
        return checkNotNull(javaClass.classLoader!!.getResourceAsStream(resource)) { "$resource is not on the classpath" }.use { it.readBytes() }
    }

    /** The library's class [name] after [change], as [problems] takes it. */
    private fun rewritten(name: String, change: (ClassVisitor) -> ClassVisitor): Pair<String, ByteArray> {
        val writer = ClassWriter(0)
        ClassReader(bytes("$pkg.$name")).accept(change(writer), 0)
        return name to writer.toByteArray()
    }

    private fun without(next: ClassVisitor, member: String) = object : ClassVisitor(Opcodes.ASM9, next) {
        override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? =
            if (name == member) null else super.visitField(access, name, descriptor, signature, value)

        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor? =
            if (name == member) null else super.visitMethod(access, name, descriptor, signature, exceptions)
    }

    private fun withAccess(next: ClassVisitor, method: String, change: (Int) -> Int) = object : ClassVisitor(Opcodes.ASM9, next) {
        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor? =
            super.visitMethod(if (name == method) change(access) else access, name, descriptor, signature, exceptions)
    }

    private fun renamed(next: ClassVisitor, method: String, to: String) = object : ClassVisitor(Opcodes.ASM9, next) {
        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor? =
            super.visitMethod(access, if (name == method) to else name, descriptor, signature, exceptions)
    }

    /** Adds `void name()`: abstract, or with an empty body when [access] does not say abstract. */
    private fun withMethod(next: ClassVisitor, name: String, access: Int) = object : ClassVisitor(Opcodes.ASM9, next) {
        override fun visitEnd() {
            super.visitMethod(access, name, "()V", null, null).apply {
                if (access and Opcodes.ACC_ABSTRACT == 0) {
                    visitCode()
                    visitInsn(Opcodes.RETURN)
                    visitMaxs(0, 1)
                }
                visitEnd()
            }
            super.visitEnd()
        }
    }

    private fun asInterface(next: ClassVisitor) = object : ClassVisitor(Opcodes.ASM9, next) {
        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<String>?) =
            super.visit(version, access or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT, name, signature, superName, interfaces)
    }
}
