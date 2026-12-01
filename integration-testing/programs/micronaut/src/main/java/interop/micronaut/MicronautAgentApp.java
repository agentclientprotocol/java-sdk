package interop.micronaut;

import java.util.HashMap;
import java.util.Map;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.Micronaut;
import io.micronaut.runtime.server.EmbeddedServer;

/**
 * The launcher contract (integration-testing/README.md, "Contracts") over a Micronaut application
 * whose {@code @AcpAgent} bean ({@link MicronautSmokeAgent}) acp-micronaut serves:
 * {@code --transport stdio}, or {@code --transport http|ws --port <port>}, which prints
 * {@code READY <port>} once Micronaut's own HTTP server, which serves the agent at {@code /acp},
 * accepts connections. This class only maps the flags onto {@code acp.agent.*} and
 * {@code micronaut.server.port} settings. Over stdio no HTTP server starts (the context is started
 * without {@code Micronaut.run}) and the process exits when its input ends; over HTTP it runs until
 * SIGTERM.
 */
public final class MicronautAgentApp {

	private MicronautAgentApp() {
	}

	public static void main(String[] args) {
		String transport = null;
		String port = "0";
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
				case "--transport" -> transport = value(args, ++i);
				case "--port" -> port = value(args, ++i);
				default -> usage("unknown flag " + args[i]);
			}
		}
		if (transport == null) {
			usage("--transport is required");
		}
		boolean stdio = "stdio".equals(transport);
		if (!stdio && !"http".equals(transport) && !"ws".equals(transport)) {
			usage("unknown transport " + transport);
		}
		Map<String, Object> properties = new HashMap<>();
		// Micronaut's server serves Streamable HTTP and WebSocket upgrades on /acp; -1 is a free port.
		properties.put("acp.agent.transport.type", stdio ? "stdio" : "http");
		if (stdio) {
			ApplicationContext.builder().mainClass(MicronautAgentApp.class).properties(properties).start();
			return;
		}
		properties.put("micronaut.server.port", "0".equals(port) ? "-1" : port);
		ApplicationContext context = Micronaut.build(new String[0]).mainClass(MicronautAgentApp.class).banner(false)
			.properties(properties).start();
		System.out.println("READY " + context.getBean(EmbeddedServer.class).getPort());
		System.out.flush();
	}

	private static String value(String[] args, int i) {
		if (i >= args.length) {
			usage(args[i - 1] + " needs a value");
		}
		return args[i];
	}

	private static void usage(String problem) {
		System.err.println(problem);
		System.err.println("usage: agent.sh --transport stdio | --transport http|ws --port <port>");
		System.exit(2);
	}

}
