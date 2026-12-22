package matcher.gui.srcprocess;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier.Keyword;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.nodeTypes.NodeWithParameters;
import com.github.javaparser.ast.nodeTypes.NodeWithType;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.PrimitiveType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.VoidType;

import matcher.model.NameType;
import matcher.model.type.ClassEnv;
import matcher.model.type.ClassInstance;
import matcher.model.type.FieldInstance;
import matcher.model.type.Matchable;
import matcher.model.type.MethodInstance;

class TypeResolver {
	public void setup(ClassInstance rootCls, NameType nameType, CompilationUnit cu, NameSanitizer sanitizer) {
		this.rootCls = rootCls;
		this.env = rootCls.getEnv();
		this.nameType = nameType;
		this.sanitizer = sanitizer;

		if (cu.getPackageDeclaration().isPresent()) {
			pkg = sanitizer.decodeQualifiedName(cu.getPackageDeclaration().get().getNameAsString().replace('.', '/'));
			wildcardImports.add(pkg.concat("/"));
		} else {
			pkg = null;
			wildcardImports.add("");
		}

		wildcardImports.add("java/lang/");

		for (ImportDeclaration imp : cu.getImports()) {
			if (imp.isStatic()) continue;

			if (imp.isAsterisk()) {
				wildcardImports.add(sanitizer.decodeQualifiedName(imp.getNameAsString().replace('.', '/')).concat("/"));
			} else {
				String name = sanitizer.decodeQualifiedName(imp.getNameAsString());
				int pos = name.lastIndexOf('.');

				if (pos != -1) imports.put(name.substring(pos + 1), name.replace('.', '/'));
			}
		}
	}

	public ClassInstance getCls(Node node) {
		StringBuilder sb = new StringBuilder();

		if (pkg != null) {
			sb.append(pkg);
			sb.append('/');
		}

		int pkgEnd = sb.length();

		do {
			if (node instanceof TypeDeclaration<?>) {
				TypeDeclaration<?> typeDecl = (TypeDeclaration<?>) node;

				String namePart = typeDecl.getName().getIdentifier();
				namePart = sanitizer.decodeName(namePart);

				if (sb.length() > pkgEnd) {
					sb.insert(pkgEnd, '$');
					sb.insert(pkgEnd, namePart);
				} else {
					sb.append(namePart);
				}
			}
		} while ((node = node.getParentNode().orElse(null)) != null);

		ClassInstance cls = getClsByName(sb.toString());

		return cls;
	}

	public <T extends CallableDeclaration<T> & NodeWithParameters<T>> MethodInstance getMethod(T methodDecl) {
		ClassInstance cls = getCls(methodDecl);
		if (cls == null) return null;

		StringBuilder sb = new StringBuilder();
		sb.append('(');

		if (methodDecl instanceof ConstructorDeclaration && cls.isEnum()) { // implicit extra String name + int ordinal for enum constructors
			sb.append("Ljava/lang/String;I");
		}

		for (Parameter p : methodDecl.getParameters()) {
			if (p.isVarArgs()) sb.append('[');
			sb.append(toDesc(p.getType(), rootCls));
		}

		sb.append(')');

		if (methodDecl instanceof NodeWithType) {
			sb.append(toDesc(((NodeWithType<?, ?>) methodDecl).getType(), rootCls));
		} else {
			sb.append('V');
		}

		String desc = sb.toString();
		String name;

		if (methodDecl instanceof ConstructorDeclaration) {
			name = "<init>";
		} else {
			name = sanitizer.decodeName(methodDecl.getName().getIdentifier());
		}

		MethodInstance exact = cls.getMethod(name, desc, nameType);
		if (exact != null) return exact;

		// CFR omits compiler-generated constructor parameters (the outer instance,
		// captured values, enum name/ordinal) and generic source types do not always
		// reconstruct to their erased bytecode descriptors. Rank same-name candidates
		// by the declaration types instead of rejecting these valid declarations.
		boolean constructor = methodDecl instanceof ConstructorDeclaration;
		boolean sourceStatic = methodDecl.hasModifier(Keyword.STATIC);
		MethodInstance candidate = null;
		int candidateScore = Integer.MIN_VALUE;

		for (MethodInstance method : cls.getMethods()) {
			if (!name.equals(method.getName(nameType))) continue;
			if (!constructor && method.isStatic() != sourceStatic) continue;

			int score = scoreMethod(methodDecl, method, constructor);
			if (score < candidateScore) continue;

			if (score > candidateScore) {
				candidate = method;
				candidateScore = score;
			} else if (score != Integer.MIN_VALUE) {
				candidate = null;
			}
		}

		return candidate;
	}

	private <T extends CallableDeclaration<T> & NodeWithParameters<T>> int scoreMethod(
			T declaration, MethodInstance method, boolean constructor) {
		int sourceArgCount = declaration.getParameters().size();
		int bytecodeArgCount = method.getArgs().length;
		if (!constructor && sourceArgCount != bytecodeArgCount) return Integer.MIN_VALUE;
		if (constructor && sourceArgCount > bytecodeArgCount) return Integer.MIN_VALUE;

		int bestScore = Integer.MIN_VALUE;
		int lastOffset = constructor ? bytecodeArgCount - sourceArgCount : 0;

		for (int offset = 0; offset <= lastOffset; offset++) {
			int score = -(bytecodeArgCount - sourceArgCount);

			for (int i = 0; i < sourceArgCount; i++) {
				int typeScore = scoreType(declaration.getParameter(i).getType(), method.getArg(offset + i).getType());
				if (typeScore == Integer.MIN_VALUE) {
					score = Integer.MIN_VALUE;
					break;
				}

				score += typeScore;
			}

			if (score > bestScore) bestScore = score;
		}

		if (!constructor && declaration instanceof NodeWithType<?, ?>) {
			int returnScore = scoreType(((NodeWithType<?, ?>) declaration).getType(), method.getRetType());
			if (returnScore == Integer.MIN_VALUE) return Integer.MIN_VALUE;
			bestScore += returnScore;
		}

		return bestScore;
	}

	private int scoreType(Type sourceType, ClassInstance bytecodeType) {
		String sourceDesc = toDesc(sourceType, rootCls);
		String bytecodeDesc = getDesc(bytecodeType);
		if (sourceDesc.equals(bytecodeDesc)) return 8;

		int sourceDims = getArrayDimensions(sourceDesc);
		int bytecodeDims = bytecodeType.getArrayDimensions();
		if (sourceDims != bytecodeDims) return Integer.MIN_VALUE;

		char sourceKind = sourceDesc.charAt(sourceDims);
		char bytecodeKind = bytecodeDesc.charAt(bytecodeDims);

		// Different primitive types are conclusive. Different reference names may be a
		// generic erasure or an unavailable dependency, so retain them as a weak match.
		if (sourceKind != 'L' || bytecodeKind != 'L') return sourceKind == bytecodeKind ? 2 : Integer.MIN_VALUE;
		return 1;
	}

	private String getDesc(ClassInstance cls) {
		if (cls.isPrimitive()) return cls.getId();

		String name = cls.getName(nameType);
		if (name == null) return cls.getId();
		return cls.isArray() ? name : ClassInstance.getId(name);
	}

	private static int getArrayDimensions(String desc) {
		int ret = 0;
		while (ret < desc.length() && desc.charAt(ret) == '[') ret++;
		return ret;
	}

	public FieldInstance getField(VariableDeclarator var) {
		ClassInstance cls = getCls(var);
		if (cls == null) return null;

		String name = sanitizer.decodeName(var.getName().getIdentifier());
		String desc = toDesc(var.getType(), rootCls);

		FieldInstance exact = cls.getField(name, desc, nameType);
		return exact != null ? exact : cls.getField(name, null, nameType);
	}

	public FieldInstance getField(EnumConstantDeclaration var) {
		ClassInstance cls = getCls(var);
		if (cls == null) return null;

		String name = sanitizer.decodeName(var.getName().getIdentifier());
		String desc = !cls.isPrimitive() ? "L"+cls.getName(nameType)+";" : cls.getId();

		return cls.getField(name, desc, nameType);
	}

	private String toDesc(Type type, ClassInstance context) {
		if (type instanceof PrimitiveType) {
			PrimitiveType t = (PrimitiveType) type;

			switch (t.getType()) {
			case BOOLEAN: return "Z";
			case BYTE: return "B";
			case CHAR: return "C";
			case DOUBLE: return "D";
			case FLOAT: return "F";
			case INT: return "I";
			case LONG: return "J";
			case SHORT: return "S";
			default:
				throw new IllegalArgumentException("invalid primitive type class: "+t.getType().getClass().getName());
			}
		} else if (type instanceof VoidType) {
			return "V";
		} else if (type instanceof ClassOrInterfaceType) {
			ClassOrInterfaceType t = (ClassOrInterfaceType) type;
			String name;

			if (!t.getScope().isPresent()) {
				name = sanitizer.decodeName(t.getNameAsString());
			} else {
				List<String> parts = new ArrayList<>();

				do {
					parts.add(sanitizer.decodeName(t.getName().getIdentifier()));
				} while ((t = t.getScope().orElse(null)) != null);

				StringBuilder sb = new StringBuilder();

				for (int i = parts.size() - 1; i >= 0; i--) {
					if (sb.length() > 1) sb.append('/');
					sb.append(parts.get(i));
				}

				name = sb.toString();
			}

			assert name.indexOf('.') == -1;

			// direct lookup (for fully qualified name without nested classes)
			ClassInstance cls = getClsByName(name);
			if (cls != null) return ClassInstance.getId(name);

			// nested lookup (if name is a nested class of the context class)
			String nestedName = getName(context) + '$' + name.replace('/', '$');
			cls = getClsByName(nestedName);
			if (cls != null) return ClassInstance.getId(nestedName);

			int pkgEnd = name.lastIndexOf('/');
			int nameEnd = name.length();

			for (;;) {
				if (pkgEnd == -1) { // non-fqn (fqn without package was already checked)
					String cName = name.substring(pkgEnd + 1, nameEnd);
					String suffix = name.substring(nameEnd).replace('/', '$');

					// plain import lookup
					String importedName = imports.get(cName);

					if (importedName != null) {
						return ClassInstance.getId(importedName.concat(suffix));
					}

					// wildcard import lookup
					for (String wildcardImport : wildcardImports) {
						String fullName = wildcardImport + cName + suffix;
						cls = getClsByName(fullName);
						if (cls != null) return ClassInstance.getId(fullName);
					}

					break;
				}

				nameEnd = pkgEnd;
				pkgEnd = name.lastIndexOf('/', nameEnd - 1);

				// direct lookup (for fully qualified name with nested classes)
				String fullName = name.substring(0, nameEnd).concat(name.substring(nameEnd).replace('/', '$'));
				cls = getClsByName(fullName);
				if (cls != null) return ClassInstance.getId(fullName);
			}

			return ClassInstance.getId(name);
		} else if (type instanceof ArrayType) {
			ArrayType t = (ArrayType) type;
			Type componentType = t.getComponentType();
			int dims = 1;

			while (componentType instanceof ArrayType) {
				componentType = ((ArrayType) componentType).getComponentType();
				dims++;
			}

			StringBuilder ret = new StringBuilder();
			for (int i = 0; i < dims; i++) ret.append('[');
			ret.append(toDesc(componentType, context));

			return ret.toString();
		} else {
			throw new IllegalArgumentException("invalid type class: "+type.getClass().getName());
		}
	}

	public ClassInstance getClsByName(String name) {
		return env.getClsByName(name, nameType);
	}

	public String getName(Matchable<?> e) {
		return e.getName(nameType);
	}

	public String decodeName(String name) {
		return sanitizer.decodeName(name);
	}

	private ClassInstance rootCls;
	private ClassEnv env;
	private NameType nameType;
	private NameSanitizer sanitizer;
	private String pkg;
	private final Map<String, String> imports = new HashMap<>();
	private final List<String> wildcardImports = new ArrayList<>();
}
