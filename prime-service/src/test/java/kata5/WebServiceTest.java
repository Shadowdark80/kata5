package kata5;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

class WebServiceTest {
	private static final HttpClient client = HttpClient.newHttpClient();
	private static HttpServer consul;
	private static int consulStatus = 200;
	private static String registration;
	private static int port;

	@BeforeAll
	static void startServiceWithFakeConsul() throws Exception {
		consul = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		consul.createContext("/v1/agent/service/register", exchange -> {
			registration = new String(exchange.getRequestBody().readAllBytes());
			exchange.sendResponseHeaders(consulStatus, -1);
			exchange.close();
		});
		consul.start();
		port = freePort();
		new WebService("p1", "localhost", port, consulUrl()).start();
	}

	@AfterAll
	static void stopFakeConsul() {
		consul.stop(0);
	}

	@Test
	void returns_the_first_n_primes() throws Exception {
		HttpResponse<String> response = get("/?n=10");
		assertEquals(200, response.statusCode());
		assertEquals("[2,3,5,7,11,13,17,19,23,29]", response.body());
	}

	@Test
	void returns_boundary_amounts() throws Exception {
		assertEquals("[]", get("/?n=0").body());
		assertEquals("[2]", get("/?n=1").body());
	}

	@Test
	void identifies_the_replica_in_a_header() throws Exception {
		assertEquals("p1", get("/?n=1").headers().firstValue("X-Node").orElse(""));
	}

	@Test
	void rejects_invalid_amounts() throws Exception {
		for (String path : new String[]{"/", "/?n=", "/?n=-1", "/?n=abc", "/?n=2.5"}) {
			HttpResponse<String> response = get(path);
			assertEquals(400, response.statusCode(), path);
			assertEquals("n must be an integer zero or greater", response.body(), path);
		}
	}

	@Test
	void answers_the_health_check() throws Exception {
		HttpResponse<String> response = get("/health");
		assertEquals(200, response.statusCode());
		assertEquals("OK", response.body());
	}

	@Test
	void registers_itself_in_consul_and_stops_if_rejected() throws Exception {
		consulStatus = 200;
		int replicaPort = freePort();
		new WebService("p2", "localhost", replicaPort, consulUrl()).start();
		JsonObject json = new Gson().fromJson(registration, JsonObject.class);
		assertEquals("p2", json.get("ID").getAsString());
		assertEquals("prime_service_v1", json.get("Name").getAsString());
		assertEquals("host.docker.internal", json.get("Address").getAsString());
		assertEquals(replicaPort, json.get("Port").getAsInt());
		assertEquals("http://host.docker.internal:" + replicaPort + "/health",
				json.getAsJsonObject("Check").get("HTTP").getAsString());

		consulStatus = 500;
		int rejectedPort = freePort();
		assertThrows(IOException.class, () -> new WebService("p3", "localhost", rejectedPort, consulUrl()).start());
		assertDoesNotThrow(() -> new ServerSocket(rejectedPort).close());
	}

	private static HttpResponse<String> get(String path) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();
		return client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static String consulUrl() {
		return "http://localhost:" + consul.getAddress().getPort();
	}

	private static int freePort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}
}
