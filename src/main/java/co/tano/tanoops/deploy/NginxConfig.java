package co.tano.tanoops.deploy;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.util.Shell;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

/**
 * nginx site per environment and certbot HTTPS.
 *
 * <p>One file per environment, {@code /etc/nginx/sites-available/<app>-<env>.conf}, with a
 * server block for the frontend domain and one for the backend domain, each proxying to
 * its port on 127.0.0.1. TanoOps uploads it to {@code /etc/tanoops/nginx/} and
 * {@code nginx-site.sh} installs it only if {@code nginx -t} accepts it.
 */
public final class NginxConfig {

    /** Where TanoOps uploads the site before {@code nginx-site.sh} installs it. */
    public static final String STAGING_DIR = "/etc/tanoops/nginx";

    static final String CLIENT_MAX_BODY_SIZE = "25m";

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private NginxConfig() {
    }

    /** {@code <app>-<env>}: the site name, also the Docker Compose project name. */
    public static String siteName(AppConfig app, Environment env) {
        return app.name() + "-" + env.name();
    }

    /** The site file text. All values come from validated models. */
    public static String site(AppConfig app, Environment env) {
        return "# Managed by TanoOps for " + app.name() + " " + env.name()
                + ". Changes here are replaced when the environment is updated.\n"
                + server(env.frontendDomain(), env.ports().frontend())
                + "\n"
                + server(env.backendDomain(), env.ports().backend());
    }

    private static String server(String domain, int port) {
        return """
                server {
                    listen 80;
                    listen [::]:80;
                    server_name %s;
                    client_max_body_size %s;

                    location / {
                        proxy_pass http://127.0.0.1:%d;
                        proxy_http_version 1.1;
                        proxy_set_header Host $host;
                        proxy_set_header X-Real-IP $remote_addr;
                        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
                        proxy_set_header X-Forwarded-Proto $scheme;
                        proxy_set_header Upgrade $http_upgrade;
                        proxy_set_header Connection $tanoops_connection_upgrade;
                        proxy_read_timeout 120s;
                    }
                }
                """.formatted(domain, CLIENT_MAX_BODY_SIZE, port);
    }

    /** Uploads the site, then installs it safely (restored if nginx refuses it). */
    public static List<Step> install(AppConfig app, Environment env) {
        String name = siteName(app, env);
        return List.of(
                new Step.Upload("Upload the nginx site " + name, STAGING_DIR + "/" + name + ".conf",
                        site(app, env).getBytes(StandardCharsets.UTF_8), 0644),
                new Step.Script("Install the nginx site " + name, "nginx-site.sh", List.of(name), true));
    }

    /**
     * certbot certificates for both domains, with HTTP redirected to HTTPS. certbot renews
     * them automatically.
     *
     * @param email for expiry notices from Let's Encrypt; null or blank for none
     */
    public static Step.Command https(AppConfig app, Environment env, String email) {
        StringBuilder command = new StringBuilder("certbot --nginx --non-interactive --agree-tos --redirect")
                .append(" --cert-name ").append(Shell.quote(siteName(app, env)));
        if (email == null || email.isBlank()) {
            command.append(" --register-unsafely-without-email");
        } else if (EMAIL.matcher(email.strip()).matches()) {
            command.append(" -m ").append(Shell.quote(email.strip()));
        } else {
            throw new IllegalArgumentException("Not an email address: " + email);
        }
        command.append(" -d ").append(Shell.quote(env.frontendDomain()))
                .append(" -d ").append(Shell.quote(env.backendDomain()));
        return new Step.Command("HTTPS certificates for " + env.frontendDomain() + " and " + env.backendDomain(),
                command.toString(), true);
    }
}
