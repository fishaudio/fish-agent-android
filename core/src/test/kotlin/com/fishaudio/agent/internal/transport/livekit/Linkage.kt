package com.fishaudio.agent.internal.transport.livekit

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/**
 * Finds what compiled classes use from a library that the library, as it is
 * on the classpath now, does not have.
 *
 * Classes are compiled against one version of a library and can run with
 * another. Nothing is checked in between: a method that was renamed, or a
 * method added to an interface the classes implement, is an error only when
 * the code that uses it runs. This reads the class files the way the runtime
 * links them and reports each such use before anything runs.
 *
 * It reports a use of
 * - a class that is not there,
 * - a field or method that is not there, in the class or in what it extends,
 * - a member that changed between static and not static,
 * - a class or member that the class may not use anymore: one that is private
 *   now, kept to its package, or protected where the class does not extend it,
 * - a method called on a class that became an interface, or the reverse,
 * - an interface or abstract class with an abstract method that the class
 *   implementing it, or the lambda made for it, does not have.
 *
 * It cannot see a constant whose value changed, since the compiler copied
 * the old value, or a method that still exists and does something else. Nor
 * does it follow which object a protected member is used on, which the
 * runtime also looks at: for a class that extends the member's class, the
 * member counts as usable.
 */
internal class Linkage(
    /** The bytes of a class by its internal name (`a/b/C`), or null when it is not on the classpath. */
    private val classBytes: (String) -> ByteArray?,
    /** Whether a class, by its internal name, belongs to the library whose uses are checked. */
    private val inLibrary: (String) -> Boolean,
) {
    private val shapes = HashMap<String, Shape?>()

    /** The library's classes that [classFile] uses, by internal name. */
    fun libraryClassesUsedBy(classFile: ByteArray): Set<String> {
        val uses = Uses(classFile)
        val named = uses.classes + uses.members.map { it.owner } + uses.lambdas.map { it.type }
        return named.filterTo(LinkedHashSet(), inLibrary)
    }

    /** What is wrong with the uses in [classFile], one line for each, or nothing. */
    fun problems(classFile: ByteArray): List<String> {
        val uses = Uses(classFile)
        val user = "used by ${uses.name.dotted()}"
        val problems = LinkedHashSet<String>()

        val owners = uses.members.map { it.owner }
        for (name in (uses.classes + owners + uses.lambdas.map { it.type }).filter(inLibrary)) {
            if (shape(name) == null) problems += "${name.dotted()}: no such class, $user"
        }
        val self = Shape(classFile)
        // The classes the runtime resolves for this one, and so asks whether it may use them. A class
        // that is only named in a descriptor is not among them.
        val resolved = listOfNotNull(self.superName) + self.interfaces + owners + uses.lambdas.map { it.type }
        for (name in resolved.distinct().filter(inLibrary)) {
            val used = shape(name) ?: continue
            if (!used.isPublic && used.packageName != self.packageName) problems += "${name.dotted()}: the class is no longer public, $user"
        }
        for (member in uses.members) {
            if (!inLibrary(member.owner)) continue
            val owner = shape(member.owner) ?: continue
            problemWith(member, owner, self)?.let { problems += "${member.readable()}: $it, $user" }
        }
        if (!self.isAbstract) {
            for (method in unimplemented(supertypes = hierarchy(self), classes = classChain(self))) {
                problems += "$method: not implemented by ${self.name.dotted()}"
            }
        }
        for (lambda in uses.lambdas) {
            if (!inLibrary(lambda.type)) continue
            val type = shape(lambda.type) ?: continue
            val root = listOfNotNull(shape(OBJECT))
            for (method in unimplemented(supertypes = hierarchy(type), classes = root, alsoImplemented = lambda.method)) {
                problems += "$method: not implemented by a lambda in ${self.name.dotted()}, which has only ${lambda.method.name}"
            }
        }
        return problems.toList()
    }

    private fun problemWith(use: MemberUse, owner: Shape, user: Shape): String? {
        val kind = if (use.isField) "field" else "method"
        if (!use.isField && use.onInterface != owner.isInterface) {
            return if (owner.isInterface) "${owner.name.dotted()} is an interface now" else "${owner.name.dotted()} is a class now"
        }
        // A constructor is looked up in the class itself; everything else also in what the class extends.
        val unreadable = LinkedHashSet<String>()
        val searched = if (use.key.name == "<init>") listOf(owner) else hierarchy(owner, unreadable)
        val declaring = searched.firstOrNull { use.key in (if (use.isField) it.fields else it.methods) }
        val access = declaring?.let { (if (use.isField) it.fields else it.methods)[use.key] }
        return when {
            access == null && unreadable.isNotEmpty() ->
                "cannot be looked up: ${unreadable.first().dotted()}, which ${owner.name.dotted()} extends, is not on the classpath"
            access == null -> "no such $kind"
            use.isStatic && access and Opcodes.ACC_STATIC == 0 -> "the $kind is no longer static"
            !use.isStatic && access and Opcodes.ACC_STATIC != 0 -> "the $kind is static now"
            else -> keptFrom(user, access, declaring)?.let { "the $kind is $it now" }
        }
    }

    /**
     * How a member with [access], declared in [declaring], is kept from
     * [user]: `private`, `package-private` or `protected`. Null when [user]
     * may use it.
     */
    private fun keptFrom(user: Shape, access: Int, declaring: Shape): String? = when {
        access and Opcodes.ACC_PUBLIC != 0 || declaring.name == user.name -> null
        access and Opcodes.ACC_PRIVATE != 0 -> "private"
        // What is not public or private is for the classes of its package, protected or not.
        declaring.packageName == user.packageName -> null
        access and Opcodes.ACC_PROTECTED == 0 -> "package-private"
        // And what is protected also for the classes that extend its class.
        classChain(user).none { it.name == declaring.name } -> "protected"
        else -> null
    }

    /**
     * The library's abstract methods among [supertypes] that nothing
     * implements: no class in [classes], and no interface with a default.
     */
    private fun unimplemented(supertypes: List<Shape>, classes: List<Shape>, alsoImplemented: MemberKey? = null): List<String> {
        fun Int.isConcrete() = this and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_STATIC) == 0
        val defaults = supertypes.filter { it.isInterface }
        return supertypes.filter { inLibrary(it.name) }.flatMap { type ->
            type.methods
                .filter { (key, access) ->
                    access and Opcodes.ACC_ABSTRACT != 0 &&
                        key != alsoImplemented &&
                        classes.none { it.methods[key]?.isConcrete() == true } &&
                        defaults.none { it.methods[key]?.isConcrete() == true }
                }
                .map { (key, _) -> key.readable(type.name, isField = false) }
        }.distinct()
    }

    /**
     * A class with everything it extends and implements, itself first. A
     * class that is not on the classpath ends its branch and is added to
     * [unreadable].
     */
    private fun hierarchy(start: Shape, unreadable: MutableSet<String> = HashSet()): List<Shape> {
        val seen = LinkedHashMap<String, Shape>()
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (seen.putIfAbsent(next.name, next) != null) continue
            for (name in listOfNotNull(next.superName) + next.interfaces) {
                shape(name)?.let(queue::add) ?: unreadable.add(name)
            }
        }
        return seen.values.toList()
    }

    /** A class and its superclasses, without interfaces. */
    private fun classChain(start: Shape): List<Shape> = generateSequence(start) { it.superName?.let(::shape) }.toList()

    private fun shape(name: String): Shape? {
        if (name !in shapes) shapes[name] = classBytes(name)?.let(::Shape)
        return shapes[name]
    }

    private companion object {
        const val OBJECT = "java/lang/Object"
    }
}

/** A field or method as the runtime looks it up: by name and descriptor. */
private data class MemberKey(val name: String, val descriptor: String) {
    fun readable(owner: String, isField: Boolean): String {
        val member = "${owner.dotted()}.$name"
        if (isField) return "$member: ${Type.getType(descriptor).className}"
        val arguments = Type.getArgumentTypes(descriptor).joinToString(", ") { it.className }
        return "$member($arguments): ${Type.getReturnType(descriptor).className}"
    }
}

private class MemberUse(val owner: String, val key: MemberKey, val isField: Boolean, val isStatic: Boolean, val onInterface: Boolean) {
    fun readable(): String = key.readable(owner, isField)
}

/** A lambda made for [type], which implements [method] and nothing else. */
private class LambdaUse(val type: String, val method: MemberKey)

/** What a class declares, which is all that linking looks at. */
private class Shape(bytes: ByteArray) {
    lateinit var name: String
    var superName: String? = null
    var interfaces: List<String> = emptyList()
    val fields = HashMap<MemberKey, Int>()
    val methods = HashMap<MemberKey, Int>()
    private var access = 0

    val isInterface: Boolean get() = access and Opcodes.ACC_INTERFACE != 0
    val isAbstract: Boolean get() = access and Opcodes.ACC_ABSTRACT != 0
    val isPublic: Boolean get() = access and Opcodes.ACC_PUBLIC != 0

    /** The package as the runtime compares it, `a/b` for `a/b/C`. */
    val packageName: String get() = name.substringBeforeLast('/', "")

    init {
        val declarations = object : ClassVisitor(Opcodes.ASM9) {
            override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<String>?) {
                this@Shape.name = name
                this@Shape.access = access
                this@Shape.superName = superName
                this@Shape.interfaces = interfaces.orEmpty().toList()
            }

            override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                fields[MemberKey(name, descriptor)] = access
                return null
            }

            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor? {
                methods[MemberKey(name, descriptor)] = access
                return null
            }
        }
        ClassReader(bytes).accept(declarations, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    }
}

/** Every class, field and method a class file names in what it declares and in its code. */
private class Uses(classFile: ByteArray) {
    lateinit var name: String
    val classes = LinkedHashSet<String>()
    val members = ArrayList<MemberUse>()
    val lambdas = ArrayList<LambdaUse>()

    init {
        ClassReader(classFile).accept(Declarations(), ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    }

    private fun use(type: Type) {
        when (type.sort) {
            Type.ARRAY -> use(type.elementType)
            Type.OBJECT -> classes += type.internalName
            Type.METHOD -> (type.argumentTypes + type.returnType).forEach(::use)
        }
    }

    private fun use(handle: Handle) {
        val isField = handle.tag <= Opcodes.H_PUTSTATIC
        val isStatic = handle.tag in listOf(Opcodes.H_GETSTATIC, Opcodes.H_PUTSTATIC, Opcodes.H_INVOKESTATIC)
        members += MemberUse(handle.owner, MemberKey(handle.name, handle.desc), isField, isStatic, handle.isInterface)
        use(Type.getType(handle.desc))
    }

    private fun useConstant(value: Any?) {
        when (value) {
            is Type -> use(value)
            is Handle -> use(value)
        }
    }

    private inner class Declarations : ClassVisitor(Opcodes.ASM9) {
        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<String>?) {
            this@Uses.name = name
            classes += listOfNotNull(superName) + interfaces.orEmpty()
        }

        override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
            use(Type.getType(descriptor))
            return null
        }

        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor {
            use(Type.getMethodType(descriptor))
            classes += exceptions.orEmpty()
            return Code()
        }
    }

    private inner class Code : MethodVisitor(Opcodes.ASM9) {
        // The operand is a class name, or for an array of classes its descriptor.
        override fun visitTypeInsn(opcode: Int, type: String) = use(Type.getObjectType(type))

        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
            val isStatic = opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC
            members += MemberUse(owner, MemberKey(name, descriptor), isField = true, isStatic = isStatic, onInterface = false)
            use(Type.getType(descriptor))
        }

        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
            use(Type.getMethodType(descriptor))
            // A method called on an array (`clone`) is the runtime's own.
            if (owner.startsWith("[")) return use(Type.getObjectType(owner))
            members += MemberUse(owner, MemberKey(name, descriptor), isField = false, isStatic = opcode == Opcodes.INVOKESTATIC, onInterface = isInterface)
        }

        override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrap: Handle, vararg arguments: Any?) {
            use(Type.getMethodType(descriptor))
            use(bootstrap)
            arguments.forEach(::useConstant)
            // A lambda: the call returns an object of the interface, which has the one
            // method named here, with the descriptor in the first argument.
            val implemented = arguments.firstOrNull() as? Type
            if (bootstrap.owner == "java/lang/invoke/LambdaMetafactory" && implemented != null) {
                lambdas += LambdaUse(Type.getReturnType(descriptor).internalName, MemberKey(name, implemented.descriptor))
            }
        }

        override fun visitLdcInsn(value: Any?) = useConstant(value)

        override fun visitMultiANewArrayInsn(descriptor: String, dimensions: Int) = use(Type.getType(descriptor))

        override fun visitTryCatchBlock(start: Label, end: Label, handler: Label, type: String?) {
            type?.let(classes::add)
        }
    }
}

private fun String.dotted(): String = replace('/', '.')
