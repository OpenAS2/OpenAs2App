/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.openas2.cmd.processor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.ssl.SSLContextConfigurator;
import org.glassfish.grizzly.ssl.SSLEngineConfigurator;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpContainer;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpServerFactory;
import org.glassfish.jersey.server.ContainerFactory;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.jackson.JacksonFeature;
import org.openas2.OpenAS2Exception;
import org.openas2.Session;
import org.openas2.cmd.Command;
import org.openas2.cmd.CommandResult;
import org.openas2.cmd.processor.restapi.ApiAuthenticator;
import org.openas2.cmd.processor.restapi.ApiResource;
import org.openas2.cmd.processor.restapi.ApiPermissions;
import org.openas2.cmd.processor.restapi.AuthenticationRequestFilter;
import org.openas2.cmd.processor.restapi.BasicAuthenticator;
import org.openas2.cmd.processor.restapi.CORSFilter;
import org.openas2.cmd.processor.restapi.LoggerRequestFilter;
import org.openas2.cmd.processor.restapi.OidcAuthenticator;
import org.openas2.util.Properties;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import org.glassfish.jersey.message.filtering.EntityFilteringFeature;
import org.glassfish.jersey.message.filtering.SecurityEntityFilteringFeature;
import org.glassfish.jersey.server.filter.RolesAllowedDynamicFeature;
/**
 * @author javier
 */
public class RestCommandProcessor extends BaseCommandProcessor {

    /** Turns the administrator's Basic login off when "false", for example once OIDC is in use. */
    public static final String PARAM_BASIC_AUTH_ENABLED = "basic_auth_enabled";
    /** The prefix of the properties that can supply a setting not given on the command processor element. */
    public static final String PROPERTY_PREFIX = "restapi.command.processor.";

    private final Logger logger = LoggerFactory.getLogger(RestCommandProcessor.class);
    public static final String BASE_URI = "http://localhost:8080/";
    private HttpServer server;

    @Override
    public void schedule(ScheduledExecutorService executor) throws OpenAS2Exception {
        // Do nothing. Everything is set up in the method init.
    } 

    @Override
    public void processCommand() throws Exception {
        // This method is never called because schedule is overriden.
    }

    public CommandResult feedCommand(String commandText, List<String> params) throws Exception {
        CommandResult result = null;
        if (commandText != null && commandText.length() > 0) {
            String commandName = commandText.toLowerCase();
            if (commandName.equals(StreamCommandProcessor.SERVER_EXIT_COMMAND)) {
                terminate();
            } else {
                Command cmd = getCommand(commandName);
                if (cmd != null) {
                    result = cmd.execute(params.toArray());
                } else {
                    result = new CommandResult(StreamCommandProcessor.COMMAND_NOT_FOUND);
                    List<Command> l = getCommands();
                    for (int i = 0; i < l.size(); i++) {
                        cmd = l.get(i);
                        result.getResults().add(cmd.getName());
                    }
                }
            }
        }
        return result;
    }

    @Override
    public void destroy() throws Exception {
        try {
            super.destroy();
            server.shutdown();
            logger.info(this.getName() + " destroyed...");
        } catch (Exception e) {
            logger.error("failed to cleanup RestAPI command processor", e);
            throw e;
        }
    }

    /**
     * A setting from the command processor element in config.xml, or else from the property
     * "restapi.command.processor.&lt;name&gt;", or else the default.
     * <p>
     * The other REST settings are attributes on the element filled from properties with "$properties.x$", but such
     * a reference fails startup when the property is missing, so an optional setting added that way would force
     * every existing config.xml to change. Reading the property directly keeps the new settings optional.
     */
    static String setting(Map<String, String> parameters, String name, String defaultValue) {
        String value = parameters.get(name);
        if (value == null || value.trim().length() == 0) {
            value = Properties.getProperty(PROPERTY_PREFIX + name, defaultValue);
        }
        return value == null || value.trim().length() == 0 ? defaultValue : value.trim();
    }

    /**
     * A true/false setting. Anything else stops the server starting: read as false, a typing mistake in
     * basic_auth_enabled would lock everyone out and one in oidc_enabled would silently leave OIDC off.
     */
    static boolean booleanSetting(Map<String, String> parameters, String name, boolean defaultValue) throws OpenAS2Exception {
        String value = setting(parameters, name, String.valueOf(defaultValue));
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        throw new OpenAS2Exception("The REST API setting " + name + " must be true or false, not: " + value);
    }

    /**
     * Builds the ways a REST API caller can authenticate: the administrator's Basic login unless it is turned off,
     * and OIDC bearer tokens if they are turned on.
     *
     * @param parameters - the command processor's settings
     * @param userId - the administrator's user ID
     * @param password - the administrator's password
     * @return the authenticators, possibly empty
     * @throws OpenAS2Exception if a setting is not valid or OIDC is turned on with settings that cannot work
     */
    static List<ApiAuthenticator> buildAuthenticators(Map<String, String> parameters, String userId, String password)
            throws OpenAS2Exception {
        Logger log = LoggerFactory.getLogger(RestCommandProcessor.class);
        List<ApiAuthenticator> authenticators = new ArrayList<ApiAuthenticator>();
        if (booleanSetting(parameters, PARAM_BASIC_AUTH_ENABLED, true)) {
            authenticators.add(new BasicAuthenticator(userId, password));
        } else {
            log.info("The REST API administrator login (userid/password) is turned off");
        }
        if (booleanSetting(parameters, OidcAuthenticator.PARAM_ENABLED, false)) {
            Map<String, String> oidc = new HashMap<String, String>();
            for (String name : new String[] {OidcAuthenticator.PARAM_ISSUER, OidcAuthenticator.PARAM_AUDIENCE,
                OidcAuthenticator.PARAM_JWKS_URI, OidcAuthenticator.PARAM_ROLES_CLAIM, OidcAuthenticator.PARAM_SUBJECT_CLAIM,
                OidcAuthenticator.PARAM_USERNAME_CLAIM, OidcAuthenticator.PARAM_CLOCK_SKEW_SECONDS}) {
                oidc.put(name, setting(parameters, name, null));
            }
            OidcAuthenticator authenticator = new OidcAuthenticator(oidc);
            authenticator.start();
            authenticators.add(authenticator);
        }
        if (authenticators.isEmpty()) {
            log.warn("Neither the administrator login nor OIDC is enabled for the REST API,"
                    + " so every request will be refused");
        }
        return authenticators;
    }

    @Override
    public void init(Session session, Map<String, String> parameters) throws OpenAS2Exception {
        try {
            super.init(session, parameters);            
            logger.info(this.getName() + " initialized...");
            // create a resource config that scans for JAX-RS resources and providers
            final String userId = parameters.getOrDefault("userid", "admin");
            final String password = parameters.getOrDefault("password", "admin"); 
            ApiResource.setProcessor(this);
            LoggerRequestFilter.setLogger(logger);
            AuthenticationRequestFilter.setAuthenticators(buildAuthenticators(parameters, userId, password));
            // The roles callers' credentials can carry, and the permissions each grants
            ApiPermissions.configureRoles(Properties.getProperties());
            // Only the API's own origin and the origins listed here get CORS access (see CORSFilter)
            CORSFilter.setAllowedOrigins(parameters.getOrDefault("cors_allowed_origins",
                    Properties.getProperty(CORSFilter.ALLOWED_ORIGINS_PROP, "")));
            // Now needed to define packages in Jersey 3.0
            final ResourceConfig rc = new ResourceConfig();
            rc.packages("org.openas2.cmd.processor.restapi");
            rc.packages("org.glassfish.jersey.jackson");
            rc.register(SecurityEntityFilteringFeature.class);
            rc.register(EntityFilteringFeature.class);
            rc.register(RolesAllowedDynamicFeature.class);
            rc.register(JacksonFeature.class);
            //rc.registerClasses(LoggerRequestFilter.class);
            URI baseUri = URI.create(parameters.getOrDefault("baseuri", BASE_URI));
            CORSFilter.setOwnOrigin(baseUri);


            logger.info("Creating and starting a new instance of grizzly http server");
            logger.info("Exposing the Jersey application at " + baseUri);
            if (baseUri.getScheme().equalsIgnoreCase("https")) {
                //Secure Server
                SSLContextConfigurator sslCon = new SSLContextConfigurator();
                String keystore = parameters.get("ssl_keystore");
                if (null == keystore) {
                    throw new RuntimeException("Missing SSL Keystore parameter in the configuration. You cannot use SSL without a Certificate");
                }
                sslCon.setKeyStoreFile(keystore);
                sslCon.setKeyStorePass(parameters.getOrDefault("ssl_keystore_password", ""));
                sslCon.setSecurityProtocol(parameters.getOrDefault("ssl_protocol", "TLS"));

                GrizzlyHttpContainer container = ContainerFactory.createContainer(GrizzlyHttpContainer.class, rc);
                SSLEngineConfigurator sslEngineConfigurator = new SSLEngineConfigurator(sslCon, false, false, false);
                server = GrizzlyHttpServerFactory.createHttpServer(baseUri, container, true, sslEngineConfigurator, true);
            } else {
                server = GrizzlyHttpServerFactory.createHttpServer(baseUri, rc);
            }
            server.start();
        } catch (IOException ex) {
            LoggerFactory.getLogger(RestCommandProcessor.class.getName()).error(null, ex);
            throw new OpenAS2Exception(ex);
        } catch (RuntimeException ex) {
            LoggerFactory.getLogger(RestCommandProcessor.class.getName()).error(null, ex);
            throw new OpenAS2Exception(ex);
        }
    }

}
