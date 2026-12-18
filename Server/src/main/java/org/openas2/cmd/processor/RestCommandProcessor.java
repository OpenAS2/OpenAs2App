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
import org.openas2.cmd.processor.restapi.ApiResource;
import org.openas2.cmd.processor.restapi.ApiPermissions;
import org.openas2.cmd.processor.restapi.AuthenticationRequestFilter;
import org.openas2.cmd.processor.restapi.CORSFilter;
import org.openas2.cmd.processor.restapi.LoggerRequestFilter;
import org.openas2.util.Properties;

import java.io.IOException;
import java.net.URI;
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
            AuthenticationRequestFilter.setCredentials(userId, password);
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
