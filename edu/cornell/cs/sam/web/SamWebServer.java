package edu.cornell.cs.sam.web;

import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.servlet.DefaultServlet;
import org.eclipse.jetty.servlet.ServletContextHandler;
import org.eclipse.jetty.servlet.ServletHolder;
import org.eclipse.jetty.util.resource.Resource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Boots an embedded Jetty server that serves the SaM web UI and JSON API.
 */
public final class SamWebServer {
	private static final int DEFAULT_PORT = 8080;

	public static void main(String[] args) throws Exception {
		int port = DEFAULT_PORT;
		if (args.length > 0) {
			try {
				port = Integer.parseInt(args[0]);
			}
			catch (NumberFormatException ignored) {
				System.err.println("Invalid port specified, falling back to " + DEFAULT_PORT);
			}
		}

		SamSessionManager sessions = new SamSessionManager();
		Server server = new Server(port);

		ServletContextHandler context = new ServletContextHandler(ServletContextHandler.SESSIONS);
		context.setContextPath("/");
		context.setBaseResource(resolveStaticResource());
		context.addServlet(new ServletHolder(new SamApiServlet(sessions)), "/api/*");

		ServletHolder staticHolder = new ServletHolder("static", DefaultServlet.class);
		staticHolder.setInitParameter("dirAllowed", "false");
		staticHolder.setInitParameter("welcomeServlets", "true");
		staticHolder.setInitParameter("redirectWelcome", "true");
		context.addServlet(staticHolder, "/");

		server.setHandler(context);

		try {
			server.start();
			System.out.println("SaM web server started on port " + port);
			server.join();
		}
		finally {
			server.destroy();
		}
	}

	private static Resource resolveStaticResource() throws IOException {
		Resource classpath = Resource.newClassPathResource("/web");
		if (classpath != null && classpath.exists()) return classpath;

		Path fsPath = Paths.get("web").toAbsolutePath().normalize();
		if (Files.exists(fsPath)) return Resource.newResource(fsPath.toUri());

		throw new IOException("Unable to locate web UI resources (expected classpath:/web or ./web).");
	}
}
