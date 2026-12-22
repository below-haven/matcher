package matcher.gui.srcprocess;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.benf.cfr.reader.api.CfrDriver;
import org.benf.cfr.reader.api.ClassFileSource;
import org.benf.cfr.reader.api.OutputSinkFactory;
import org.benf.cfr.reader.api.SinkReturns.Decompiled;
import org.benf.cfr.reader.api.SinkReturns.ExceptionMessage;
import org.benf.cfr.reader.bytecode.analysis.parse.utils.Pair;

import matcher.core.Matcher;
import matcher.model.NameType;
import matcher.model.type.ClassFeatureExtractor;
import matcher.model.type.ClassInstance;
import matcher.model.type.Decompiler;

public class Cfr implements Decompiler {
	@Override
	public synchronized String decompile(ClassInstance cls, ClassFeatureExtractor env, NameType nameType) {
		Map<String, String> options = new HashMap<>();
		// These are the useful non-defaults in Recaf's CFR integration. Lenient mode is
		// particularly important for the damaged and obfuscated bytecode Matcher sees.
		options.put("lenient", "true");
		options.put("comments", "false");
		options.put("showversion", "false");
		// Leave bridge and inner-class synthetic handling at CFR's defaults, as Recaf
		// does. Forcing those members into Java output can create duplicate or otherwise
		// non-source declarations which JavaParser cannot index reliably.

		Sink sink = new Sink();

		CfrDriver driver = new CfrDriver.Builder()
				.withOptions(options)
				.withClassFileSource(new Source(env, nameType))
				.withOutputSink(sink)
				.build();

		driver.analyse(Collections.singletonList(cls.getName(nameType)));

		return sink.getSource();
	}

	private static class Source implements ClassFileSource {
		Source(ClassFeatureExtractor env, NameType nameType) {
			this.env = env;
			this.nameType = nameType;
		}

		@Override
		public void informAnalysisRelativePathDetail(String usePath, String classFilePath) {
			//Matcher.LOGGER.debug("informAnalysisRelativePathDetail {} {}", usePath, classFilePath);
		}

		@Override
		public Collection<String> addJar(String jarPath) {
			Matcher.LOGGER.debug("addJar {}", jarPath);
			return Collections.emptyList();
		}

		@Override
		public String getPossiblyRenamedPath(String path) {
			return path;
		}

		@Override
		public Pair<byte[], String> getClassFileContent(String path) throws IOException {
			int suffixPos = path.indexOf(fileSuffix);
			String clsName = suffixPos >= 0 ? path.substring(0, suffixPos) : path;
			while (clsName.startsWith("/")) clsName = clsName.substring(1);
			ClassInstance cls = env.getClsByName(clsName, nameType);

			if (cls == null) {
				Matcher.LOGGER.debug("getClassFileContent missing cls: {}", clsName);
				return Pair.make(null, path);
			}

			if (cls.getAsmNodes() == null) {
				Matcher.LOGGER.debug("getClassFileContent unknown cls: {}", clsName);
				return Pair.make(null, path);
			}

			byte[] data = cls.serialize(nameType);

			return Pair.make(data, path);
		}

		private final ClassFeatureExtractor env;
		private final NameType nameType;
	}

	private static class Sink implements OutputSinkFactory {
		@Override
		public List<SinkClass> getSupportedSinks(SinkType sinkType, Collection<SinkClass> available) {
			List<SinkClass> ret = new ArrayList<>(2);

			if (sinkType == SinkType.JAVA && available.contains(SinkClass.DECOMPILED)) {
				ret.add(SinkClass.DECOMPILED);
			}

			if (sinkType == SinkType.EXCEPTION && available.contains(SinkClass.EXCEPTION_MESSAGE)) {
				ret.add(SinkClass.EXCEPTION_MESSAGE);
			}

			if (available.contains(SinkClass.STRING)) ret.add(SinkClass.STRING);
			return ret;
		}

		@Override
		public <T> OutputSinkFactory.Sink<T> getSink(SinkType sinkType, SinkClass sinkClass) {
			switch (sinkType) {
			case EXCEPTION:
				return value -> {
					if (value instanceof ExceptionMessage message) {
						exception = message.getThrownException();
						Matcher.LOGGER.error("CFR exception for {}: {}", message.getPath(), message.getMessage(), exception);
					} else {
						Matcher.LOGGER.error("CFR exception: {}", value);
					}
				};
			case JAVA:
				return value -> source = value instanceof Decompiled
						? ((Decompiled) value).getJava()
						: String.valueOf(value);
			case PROGRESS:
				return str -> Matcher.LOGGER.debug("CFR progress: {}", str);
			case SUMMARY:
				return str -> Matcher.LOGGER.debug("CFR summary: {}", str);
			default:
				Matcher.LOGGER.debug("Unknown CFR sink type: {}", sinkType);
				return str -> Matcher.LOGGER.debug("{}", str);
			}
		}

		String getSource() {
			if (source != null && !source.isBlank()) return source;

			throw new IllegalStateException("CFR did not produce source", exception);
		}

		private String source;
		private Throwable exception;
	}

	private static final String fileSuffix = ".class";
}
