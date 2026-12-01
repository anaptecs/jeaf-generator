/**
 * Copyright 2004 - 2019 anaptecs GmbH, Burgstr. 96, 72764 Reutlingen, Germany
 *
 * All rights reserved.
 */
package com.anaptecs.jeaf.generator.maven;

import static org.twdata.maven.mojoexecutor.MojoExecutor.configuration;
import static org.twdata.maven.mojoexecutor.MojoExecutor.element;
import static org.twdata.maven.mojoexecutor.MojoExecutor.executeMojo;
import static org.twdata.maven.mojoexecutor.MojoExecutor.executionEnvironment;
import static org.twdata.maven.mojoexecutor.MojoExecutor.goal;
import static org.twdata.maven.mojoexecutor.MojoExecutor.plugin;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FilenameFilter;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Properties;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.anaptecs.jeaf.fwk.generator.checks.CheckExclusion;
import com.anaptecs.jeaf.fwk.generator.checks.CheckExclusionCache;
import com.anaptecs.jeaf.fwk.generator.util.EnterpriseJavaType;
import com.anaptecs.jeaf.fwk.generator.util.JacksonVersion;
import com.anaptecs.jeaf.fwk.generator.util.LineEnding;
import com.anaptecs.jeaf.fwk.generator.util.ModelingTool;
import com.anaptecs.jeaf.fwk.generator.util.OpenAPIHelper;
import com.anaptecs.jeaf.fwk.generator.util.OpenAPIVersion;
import com.anaptecs.jeaf.fwk.generator.util.RESTLibrary;
import com.anaptecs.jeaf.fwk.generator.util.ReportFormat;
import com.anaptecs.jeaf.fwk.generator.util.TargetRuntime;
import com.anaptecs.jeaf.fwk.generator.util.maven.ArtifactCache;
import com.anaptecs.jeaf.fwk.generator.util.maven.ProjectArchetype;
import com.anaptecs.jeaf.fwk.generator.util.maven.UMLCoordinatesSourceType;
import com.anaptecs.jeaf.fwk.generator.workflow.GenerationProfiler;
import com.anaptecs.jeaf.fwk.tools.message.generator.ConversionResult;
import com.anaptecs.jeaf.fwk.tools.message.generator.ExcelToMessageResourceConverter;
import com.anaptecs.jeaf.fwk.tools.message.generator.MessageConstantsGenerator;
import com.anaptecs.jeaf.generator.ErrorCodes;
import com.anaptecs.jeaf.tools.api.Tools;
import com.anaptecs.jeaf.tools.api.file.FileTools;
import com.anaptecs.jeaf.tools.api.performance.Stopwatch;
import com.anaptecs.jeaf.tools.api.performance.TimePrecision;
import com.anaptecs.jeaf.tools.api.string.StringTools;
import com.anaptecs.jeaf.tools.api.xml.DocumentProperties;
import com.anaptecs.jeaf.tools.api.xml.DocumentProperties.Builder;
import com.anaptecs.jeaf.xfun.api.XFun;
import com.anaptecs.jeaf.xfun.api.checks.Assert;
import com.anaptecs.jeaf.xfun.api.checks.VerificationResult;
import com.anaptecs.jeaf.xfun.api.errorhandling.ApplicationException;
import com.anaptecs.jeaf.xfun.api.trace.Trace;
import de.plushnikov.doctorjim.ImportProcessor;
import org.apache.commons.io.FileUtils;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.BuildPluginManager;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.DirectoryScanner;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.mwe.core.WorkflowContext;
import org.eclipse.emf.mwe.core.WorkflowEngine;
import org.eclipse.xtend.typesystem.uml2.UML2Util2;
import org.twdata.maven.mojoexecutor.MojoExecutor;
import org.twdata.maven.mojoexecutor.MojoExecutor.Element;
import org.twdata.maven.mojoexecutor.MojoExecutor.ExecutionEnvironment;

@Mojo(
    name = "Generator",
    defaultPhase = LifecyclePhase.NONE,
    threadSafe = false,
    requiresDependencyResolution = ResolutionScope.TEST)

public class GeneratorMojo extends AbstractMojo {
  private static final String JAVA_FILES = "**/*.java";

  private static final String SOURCE_ENCODING = "project.build.sourceEncoding";

  private static final String DEFAULT_CUSTOM_ROOT = "CustomRoot::Root";

  private static final String PROPERTY_PREFIX = "jeaf.generator.";

  /**
   * Group ID of the old openArchitectureWare libraries.
   */
  static final String OAW_GROUP_ID = "com.anaptecs.jeaf.owalibs";

  /**
   * Log level of MWE's workflow engine in Maven's SLF4J logger.
   */
  private static final String MWE_ENGINE_LOG_LEVEL =
      "org.slf4j.simpleLogger.log.org.eclipse.emf.mwe.core.WorkflowEngine";

  /**
   * Original values (<code>null</code> if not set) of system properties that were overwritten by custom template
   * parameters. They are restored before the next module of a multi-module build is generated.
   */
  private static final Map<String, String> CUSTOM_PARAMETER_ORIGINAL_VALUES = new HashMap<>();

  /**
   * Reference to Maven project. Reference will be injected by Maven and can not be configured via POM.
   */
  @Parameter(defaultValue = "${project}", required = true, readonly = true)
  private MavenProject mavenProject;

  @Parameter(defaultValue = "${session}", readonly = true)
  private MavenSession mavenSession;

  /**
   * Descriptor of this plugin incl. its resolved dependencies. It will be injected by Maven and can not be configured
   * via POM.
   */
  @Parameter(defaultValue = "${plugin}", readonly = true)
  private PluginDescriptor pluginDescriptor;

  /**
   * UML Modeling Tool that was used to create the UML Model. By default it is assumed that MagicDraw UML was used.
   *
   * Supported values are (case sensitive): MAGIC_DRAW, ECLIPSE_PAPYRUS, OTHER
   */
  @Parameter(required = false, defaultValue = "MAGIC_DRAW")
  private ModelingTool umlModelingTool;

  /**
   * Parameter defines the type of Enterprise Java that should be used for code generation. By default JavaEE (aka JEE)
   * is used.
   *
   * Supported values are: JAVA_EE, JAKARTA_EE
   */
  @Parameter(required = false, defaultValue = "JAVA_EE")
  private EnterpriseJavaType enterpriseJavaType;

  /**
   * Directory which contains all XMI files. The files have to be exported from MagicDraw UML using its Eclipse UML2
   * Export v2.x (File - Export To - Eclipse UML2 (v2.0x) XMI File)
   */
  @Parameter(required = false)
  private String xmiDirectory;

  /**
   * Group ID of the artifact that contains the XMI files of the UML model.
   *
   * The UML model can either be defined by pointing to the directory where the XMI files are located directly or by
   * referencing an artifact that contains the XMI files.
   */
  @Parameter(required = false)
  private String modelArtifactGroupID;

  /**
   * Artifact ID of the artifact that contains the XMI files of the UML model.
   *
   * The UML model can either be defined by pointing to the directory where the XMI files are located directly or by
   * referencing an artifact that contains the XMI files.
   */
  @Parameter(required = false)
  private String modelArtifactArtifactID;

  /**
   * XMI Path inside the artifact that contains the XMI files of the UML model.
   */
  @Parameter(required = false)
  private String modelArtifactXMIPath;

  /**
   * Name of the model file that should be used. Usually it has the same name as the MagicDraw UML project. Only the
   * name of the file has to be provided as we assume that the file is located in the XMI directory.
   */
  @Parameter(required = false)
  private String umlModelFile;

  /**
   * Name of the file that contains the JEAF Generator Metamodel (JMM). Usually the default value "JMM.profile.uml" can
   * be used. Only the name of the file has to be provided as we assume that the file is located in the XMI directory.
   */
  @Parameter(required = false, defaultValue = "JMM.profile.uml")
  private String jmmProfileFile;

  /**
   * In addition to standard profile of JEAF Generator it is also possible to add a custom profile that contains your
   * own stereotypes.
   */
  @Parameter(required = false)
  private String customProfileFile;

  /**
   * Name of the root template for customer specific extensions
   */
  @Parameter(required = false, defaultValue = DEFAULT_CUSTOM_ROOT)
  private String customRootTemplate;

  /**
   * Element can be used to pass parameters to custom templates as key value pairs. The parameters are available for the
   * template as system properties.
   */
  @Parameter(required = false)
  private Map<String, String> customTemplateParameters;

  /**
   * By default custom templates are only executed in case that also default templates are executed. Using this switch
   * is it also possible to only execute custom templates.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean enforceCustomTemplateExecution;

  /**
   * List of custom check files that will be used to run customer specific checks of the UML model.
   */
  @Parameter(required = false, defaultValue = " ")
  private List<String> customCheckFiles;

  /**
   * Name of the model elements that should be excluded from non-mandatory checks. Non-mandatory checks are checks that
   * are not required to produce legal code. Typical examples for such checks are custom checks that are used to enforce
   * project-specific guidelines.<br/>
   * <br/>
   * It is possible to either exclude an model element from all non-mandatory checks or to just disable certain checks.
   * Checks are referenced in <code>excludedChecks</code> by their code: built-in checks by their error code (e.g.
   * <code>9202</code>), custom checks by their own code (e.g. <code>CUSTOM-4711</code>). Several codes are separated by
   * <code>;</code>, whitespace around them is ignored.
   * <br/>
   * <br/>
   * <b>Model Element Naming Schema:</b>
   * <ul>
   * <li>Class / Interface ("fully qualified name"): <code>com.anaptecs.jeaf.test.Account</code> or
   * <code>com.anaptecs.jeaf.test.MyService</code></li>
   * <li>Property ("fully qualified name of class"."property name"):
   * <code>com.anaptecs.jeaf.test.Account.name</code></li>
   * <li>Operation ("fully qualified name of class"."operation name"()):
   * <code>com.anaptecs.jeaf.test.MyService.doSomething()</code></li>
   * <li>Parameter ("fully qualified name of class"."operation name"()."parameter name"):
   * <code>com.anaptecs.jeaf.test.MyService.doSomething().size</code></li>
   * <li>Enumeration literal ("fully qualified name of enumeration"."literal name"):
   * <code>com.anaptecs.jeaf.test.Color.RED</code></li>
   * <li>Package ("fully qualified name"): <code>com.anaptecs.jeaf.test</code></li>
   * </ul>
   * <br/>
   * <b>Example Configuration:</b> <br/>
   * <code>
   * &lt;nonMandatoryCheckExclusions&gt;<br/>
   * &lt;nonMandatoryCheckExclusion&gt;<br/>
   * &lt;modelElementName&gt;com.anaptecs.jeaf.junit.otherpackage.InputSubclass&lt;/modelElementName&gt;<br/>
   * &lt;/nonMandatoryCheckExclusion&gt;<br/>
   *<br/>
   * &lt;nonMandatoryCheckExclusion&gt;<br/>
   * &lt;modelElementName&gt;com.anaptecs.jeaf.junit.openapi.service1.ProductService.testSpecialHeaderParams().authorization&lt;/modelElementName><br/>
   * &lt;excludedChecks&gt;CUSTOM-001;CUSTOM-4711&lt;/excludedChecks&gt;<br/>
   * &lt;/nonMandatoryCheckExclusion&gt;<br/>
   * <br/>
   * &lt;nonMandatoryCheckExclusion&gt;<br/>
   * &lt;modelElementName&gt;com.anaptecs.jeaf.junit.openapi.Product&lt;/modelElementName&gt;<br/>
   * &lt;excludedChecks&gt;9202;9211&lt;/excludedChecks&gt;<br/>
   * &lt;/nonMandatoryCheckExclusion&gt;<br/>
   * <br/>
   * &lt;nonMandatoryCheckExclusion&gt;<br/>
   * &lt;modelElementName&gt;com.anaptecs.jeaf.junit.otherpackage.Output.myId&lt;/modelElementName&gt;<br/>
   * &lt;/nonMandatoryCheckExclusion&gt;<br/>
   * &lt;/nonMandatoryCheckExclusions><br/>
   * </code>
   */
  @Parameter(required = false)
  private List<CheckExclusion> nonMandatoryCheckExclusions = new ArrayList<>();

  /**
   * Parameter can be used to disable all non-mandatory checks.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean disableAllNonMandatoryChecks;

  /**
   * Directory where all files that belong to the "src" directory will be written to.
   */
  @Parameter(required = false)
  private String sourceDirectory;

  /**
   * Directory where all files that belong to the "src-gen" directory will be written to.
   */
  @Parameter(required = false)
  private String sourceGenDirectory;

  /**
   * Parameter defines if src-gen directory should be cleaned before the generator runs. Cleaning means that all
   * existing files will be deleted. Cleaning src-gen directory is the proposed way to go.
   */
  @Parameter(required = false, defaultValue = "false")
  private boolean cleanSourceGen;

  /**
   * Directory where all files that belong to the "res" directory will be written to.
   */
  @Parameter(required = false)
  private String resourceDirectory;

  /**
   * Directory where all files that belong to the "res-gen" directory will be written to.
   */
  @Parameter(required = false)
  private String resourceGenDirectory;

  /**
   * Parameter defines if res-gen directory should be cleaned before the generator runs. Cleaning means that all
   * existing files will be deleted. Cleaning res-gen directory is the proposed way to go.
   */
  @Parameter(required = false, defaultValue = "false")
  private boolean cleanResourceGen;

  /**
   * Directory where all files that belong to the "src-test" directory will be written to.
   */
  @Parameter(required = false)
  private String sourceTestDirectory;

  /**
   * Directory where all files that belong to the "src-test-gen" directory will be written to.
   */
  @Parameter(required = false)
  private String sourceTestGenDirectory;

  /**
   * Parameter defines if src-test-gen directory should be cleaned before the generator runs. Cleaning means that all
   * existing files will be deleted. Cleaning src-gen directory is the proposed way to go.
   */
  @Parameter(required = false, defaultValue = "false")
  private boolean cleanSourceTestGen;

  /**
   * Directory where all files that belong to the "res-test" directory will be written to.
   */
  @Parameter(required = false)
  private String resourceTestDirectory;

  /**
   * Directory where all files that belong to the "res-test-gen" directory will be written to.
   */
  @Parameter(required = false)
  private String resourceTestGenDirectory;

  /**
   * Parameter defines if res-test-gen directory should be cleaned before the generator runs. Cleaning means that all
   * existing files will be deleted. Cleaning res-gen directory is the proposed way to go.
   */
  @Parameter(required = false, defaultValue = "false")
  private boolean cleanResourceTestGen;

  /**
   * White list of packages for the JEAF Generator. Model elements of all packages that match with the white list will
   * be handled by JEAF Generator.
   */
  @Parameter(required = false, defaultValue = " ")
  private List<String> packages;

  /**
   * Switch can be used to activate so called multi-module workflow. This mode is intended to be used for Maven
   * multi-module projects. In such cases the check of the UML model will be done only once in order to improve overall
   * performance of the Maven build.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean useMultiModuleWorkflow;

  /**
   * Switch enables profiling of model checks and code generation: the slowest templates and functions are logged, the
   * complete profile is written to <code>${project.build.directory}/jeaf-generator-profile.csv</code>.
   */
  @Parameter(required = false, defaultValue = "false", property = "jeaf.generator.profileGeneration")
  private Boolean profileGeneration;

  /**
   * List of resource files that should be ignored when generating message constants classes from resource files.
   */
  @Parameter(required = false, defaultValue = " ")
  private List<String> ignoredResourceFiles;

  /**
   * Switch defines whether custom constraints should be generated.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateCustomConstraints;

  /**
   * Switch defines whether service interfaces (non-reactive) should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateServiceInterfaces;

  /**
   * Switch can be used to generate reactive service interfaces.<br>
   * <br>
   * Please be aware that generated code will have dependency on library <b><code>Reactor Code</code></b>. <br>
   *
   * <pre>
   * &#60;dependency>
   *     &#60;groupId>io.projectreactor&#60;/groupId>
   *     &#60;artifactId>reactor-core&#60;/artifactId>
   * &#60;/dependency><br/>
   * </pre>
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateReactiveServiceInterfaces;

  /**
   * Switch defines whether service proxies should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateServiceProxies;

  /**
   * Switch defines whether service provider interfaces should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateServiceProviderInterfaces;

  /**
   * Switch defines whether service provider implementations should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateServiceProviderImpls;

  /**
   * Switch defines whether REST resources should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateRESTResources;

  /**
   * Switch can be used to generate reactive Spring REST Controllers.<br>
   * <br>
   * Please be aware that generated code will have dependency on library <b><code>Reactor Code</code></b>. <br>
   *
   * <pre>
   * &#60;dependency>
   *     &#60;groupId>io.projectreactor&#60;/groupId>
   *     &#60;artifactId>reactor-core&#60;/artifactId>
   * &#60;/dependency><br/>
   * </pre>
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateReactiveRESTResources;

  /**
   * Switch defines if target runtime specific security annotations (e.g. @RolesAllowed from JSR-250 or @PreAuthorize
   * from Spring Security) should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateSecurityAnnotation;

  /**
   * Parameter can be used to define a default security role. If defined this default security role will be used
   * whenever no explicit role is defined for an operation / REST resource.
   */
  @Parameter(required = false, defaultValue = "")
  private String defaultSecurityRoleName = "";

  /**
   * Switch defines if in case of Spring deprecated @Secured annotation should be used instead of
   * recommended @PreAuthorize.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean useDeprecatedSpringSecuredAnnotation;

  /**
   * Switch defines if request validation for REST Resources / Controllers or REST Clients (aka REST Service Proxies)
   * should be generated. If it is enabled then the generated code will have a dependency on one of the following
   * artifacts:
   * <p/>
   * <b>Spring Boot:</b>
   *
   * <pre>
   *    &#60;dependency>
   *        &#60;groupId>com.anaptecs.jeaf.validation&#60;/groupId>
   *        &#60;artifactId>jeaf-validation-api-spring&#60;/artifactId>
   *        &#60;version>${1.6.0 or higher}&#60;/version>
   *    &#60;/dependency><br/>
   * </pre>
   *
   * <b>JEAF:</b>
   *
   * <pre>
   *    &#60;dependency>
   *        &#60;groupId>com.anaptecs.jeaf.validation&#60;/groupId>
   *        &#60;artifactId>jeaf-validation-api-service-provider&#60;/artifactId>
   *        &#60;version>${1.6.0 or higher}&#60;/version>
   *    &#60;/dependency><br/>
   * </pre>
   *
   * Depending on the implementation of class <code>com.anaptecs.jeaf.validation.api.ValidationExecutor</code> it might
   * still be possible to disable / enable request validation without changing the code.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateRESTRequestValidation;

  /**
   * Switch defines if request validation for REST Resources / Controllers or REST Clients (aka REST Service Proxies)
   * should be generated. If it is enabled then the generated code will have a dependency on one of the following
   * artifacts:
   * <p/>
   * <b>Spring Boot:</b>
   *
   * <pre>
   *    &#60;dependency>
   *        &#60;groupId>com.anaptecs.jeaf.validation&#60;/groupId>
   *        &#60;artifactId>jeaf-validation-api-spring&#60;/artifactId>
   *        &#60;version>${1.6.0 or higher}&#60;/version>
   *    &#60;/dependency><br/>
   * </pre>
   *
   * <b>JEAF:</b>
   *
   * <pre>
   *    &#60;dependency>
   *        &#60;groupId>com.anaptecs.jeaf.validation&#60;/groupId>
   *        &#60;artifactId>jeaf-validation-api-service-provider&#60;/artifactId>
   *        &#60;version>${1.6.0 or higher}&#60;/version>
   *    &#60;/dependency><br/>
   * </pre>
   *
   * Depending on the implementation of class <code>com.anaptecs.jeaf.validation.api.ValidationExecutor</code> it might
   * still be possible to disable / enable response validation without changing the code.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateRESTResponseValidation;

  /**
   * Switch defines whether custom headers of a REST resource should be filtered or not. Default is <code>true</code>.
   * If custom header filtering is defined then a {@link com.anaptecs.jeaf.rest.resource.api.CustomHeaderFilter} has to
   * be provided via configuration.
   *
   * It's strongly recommended to not use custom headers at all. However, if needed then at least they should be
   * filtered.
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean filterCustomHeaders = Boolean.TRUE;

  /**
   * Parameter defines the prefix that should be used for REST paths of generated REST resources / controllers. The
   * value provided here will be used as prefix. To be a valid path it has to start with '/' and must not end with '/'.
   */
  @Parameter(required = false)
  private String restPathPrefix = "";

  /**
   * Switch defines whether REST service proxies should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateRESTServiceProxies;

  /**
   * Switch defines whether reactive REST service proxies should be generated or not.<br>
   * <br>
   * Please be aware that generated code will have dependency on library <b><code>Reactor Code</code></b>. <br>
   *
   * <pre>
   * &#60;dependency>
   *     &#60;groupId>io.projectreactor&#60;/groupId>
   *     &#60;artifactId>reactor-core&#60;/artifactId>
   * &#60;/dependency><br/>
   * </pre>
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateReactiveRESTServiceProxies;

  /**
   * Switch defines whether a default config file for REST service proxies should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateRESTServiceProxyConfigFile;

  /**
   * Switch defines whether activity interfaces should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateActivityInterfaces;

  /**
   * Switch defines whether activity implementations should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateActivityImpls;

  /**
   * Switch defines whether service objects should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateServiceObjects;

  /**
   * Switch defines whether exception classes should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateExceptionClasses;

  /**
   * Switch defines whether persistent objects should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generatePersistentObjects;

  /**
   * Switch defines whether POJO's should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generatePOJOs;

  /**
   * By default JEAF Generator does not allow type wildcards for classes using Java Generics. If you enable this switch
   * then that there is no actual type defined in a template binding in the UML model then type wildcard
   * <code><?></code> will be used.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean allowTypeWildcardsForGenerics;

  /**
   * Switch defines if <code>equals()</code> and <code>hashCode()</code> should be generated for all kinds of POJOs and
   * ServiceObjects.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateEqualsAndHashCode;

  /**
   * Switch defines if <code>equals()</code> and <code>hashCode()</code> should be generated for "normal" POJOs and
   * ServiceObjects.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateEqualsAndHashCodeForStandardClasses;

  /**
   * Switch defines if <code>equals()</code> and <code>hashCode()</code> should be generated for composite data type
   * POJOs and ServiceObjects.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateEqualsAndHashCodeForCompositeDataTypes;

  /**
   * Switch defines if <code>equals()</code> and <code>hashCode()</code> should be generated for OpenAPI data type POJOs
   * and ServiceObjects.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateEqualsAndHashCodeForOpenAPIDataTypes;

  /**
   * Switch defines if {@link Comparable} should be implemented by classes that are marked as OpenAPIDataTypes.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean implementComparableForOpenAPIDataTypes;

  /**
   * Switch can be used to enforce that OpenAPIDataTypes are not inlined in generated OpenAPI specifications. This means
   * that there will be an explicit type for all OpenAPIDataTypes.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean neverInlineOpenAPIDataTypes;

  /**
   * Switch can be used to enable that <code>NotNull</code> annotation is generated for setter and getter of single
   * valued properties.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateNotNullAnnotationForSingleValuedProperties;

  /**
   * Parameter defines the name of the <code>NotNull</code> annotation that should be used for single value properties.
   */
  @Parameter(required = false)
  private String notNullAnnotationNameForSingleValuedProperties = "";

  /**
   * Switch can be used to enable that <code>NotEmpty</code> annotation is generated for setter and getter of multi
   * valued properties.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateNotEmptyAnnotationForMultiValuedProperties;

  /**
   * Parameter defines the name of the <code>NotEmpty</code> annotation that should be used for multi value properties.
   */
  @Parameter(required = false)
  private String notEmptyAnnotationNameForMultiValuedProperties = "";

  // Services

  /**
   * Switch can be used to enable that <code>NotNull</code> annotation is generated for service operations.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateNotNullAnnotationForSingleValuedServiceParameters;

  /**
   * Parameter defines the name of the <code>NotNull</code> annotation that should be used for for service operations.
   */
  @Parameter(required = false)
  private String notNullAnnotationNameForSingleValuedServiceParameters = "";

  /**
   * Switch can be used to enable that <code>NotEmpty</code> annotation is generated for service operations.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateNotEmptyAnnotationForMultiValuedServiceParameters;

  /**
   * Parameter defines the name of the <code>NotEmpty</code> annotation that should be used for service operations.
   */
  @Parameter(required = false)
  private String notEmptyAnnotationNameForMultiValuedServiceParameters = "";

  // REST Controller

  /**
   * Switch can be used to enable that <code>NotNull</code> annotation is generated for REST resources.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateNotNullAnnotationForSingleValuedRESTParameters;

  /**
   * Parameter defines the name of the <code>NotNull</code> annotation that should be used for REST resources.
   */
  @Parameter(required = false)
  private String notNullAnnotationNameForSingleValuedRESTParameters = "";

  /**
   * Switch can be used to enable that <code>NotEmpty</code> annotation is generated for for REST resources.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateNotEmptyAnnotationForMultiValuedRESTParameters;

  /**
   * Parameter defines the name of the <code>NotEmpty</code> annotation that should be used for REST resources.
   */
  @Parameter(required = false)
  private String notEmptyAnnotationNameForMultiValuedRESTParameters = "";

  /**
   * Parameter defines the name of the <code>EnumSubset</code> annotation that should be used for validations.<br/>
   * <br/>
   * For further details please refer to <code>com.anaptecs.jeaf.validation.api.EnumSubset</code> in JEAF Validation
   * API. Besides the default value it is also possible to use a custom implementation. This must be build similar to
   * the default implementation.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.validation.api.EnumSubset")
  private String enumSubsetAnnotationClassName;

  /**
   * Parameter defines the name of the <code>TypeRestriction</code> annotation that should be used for validations.<br/>
   * <br/>
   * For further details please refer to <code>com.anaptecs.jeaf.validation.api.TypeRestriction</code> in JEAF
   * Validation API. Besides the default value it is also possible to use a custom implementation. This must be build
   * similar to the default implementation.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.validation.api.TypeRestriction")
  private String typeRestrictionAnnotationClassName;

  /**
   * Switch defines whether POJO's should be serializable or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean makePOJOsSerializable;

  /**
   * Switch defines whether generated POJO's and / or ServiceObjects should be immutable. This switch is set to true
   * then it will overrule settings from the UML model.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateImmutableClasses;

  /**
   * Switch defines if extensible enums should be generated in light-weight or heavy-weight style.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateHeavyExtensibleEnums;

  /**
   * Switch can be used to generated deprecated getter for <code>boolean</code> properties.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateDeprecatedGetterForBooleans;

  /**
   * Switch defines whether domain objects should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateDomainObjects;

  /**
   * Switch defines whether object mappers should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateObjectMappers;

  /**
   * Switch defines whether component implementation classes should be generated or not e.g. service and port
   * implementations and their bases classes.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateComponentImpls;

  /**
   * Switch defines whether component runtime classes should be generated or not e.g. components, component
   * configurations, component factories and service factories.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateComponentRuntimeClasses;

  /**
   * Switch defines whether global parts should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateGlobalParts;

  /**
   * Switch defines whether a JUnit test case for every service should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateJUnitTests;

  /**
   * Switch enables the generation of a model types report about the model parts which are configured to be processed.
   * Types report is based an model elements that are tagged with the configured stereotypes
   * {@link #typesReportStereotypes}.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateTypesReport;

  /**
   * Title of the types report.
   */
  @Parameter(required = false, defaultValue = "Model Types")
  private String typesReportName;

  /**
   * Name of the file that contains the types report. The file extension will be chosen based on the report format.
   */
  @Parameter(required = false, defaultValue = "Model_Types")
  private String typesReportFileName;

  /**
   * Name of the stereotypes that should be considered when creating types report. Multiple stereotypes have to be
   * separated using ';'.
   */
  @Parameter(required = false)
  private String typesReportStereotypes = "";

  /**
   * Switch defines if within the types report also a row for alias names should be added.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean typesReportShowAlias;

  /**
   * Switch defines the name of the alias row.
   */
  @Parameter(required = false, defaultValue = "Alias")
  private String typesReportAliasRowName;

  /**
   * Switch defines if for types report also the package of every type should be shown.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean typesReportShowPackage;

  /**
   * Switch defines if for types report also properties of every type should be added.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean typesReportShowProperties;

  /**
   * Switch defines if for types report content should be grouped by package.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean typesReportGroupByPackage;

  /**
   * Switch enables the generation of a detailed model report. A model report contains detailed information about all
   * model elements. There will be one file per package.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateModelReport;

  /**
   * Parameter can be used to provide the publishing date of the next major version of an API. This date will used to
   * identify which deprecation will be removed / breaking changes will become active with the next major version.
   */
  @Parameter(required = false, defaultValue = "")
  private String nextMajorReleasePublishingDate = "";

  /**
   * Parameter can be used to provide the version number of the next major version of an API.
   */
  @Parameter(required = false, defaultValue = "")
  private String nextMajorReleaseVersion = "";

  /**
   * Switch enables the generation of a breaking changes report about the model parts which are configured to be
   * processed. Breaking changes report is based an model elements that are tagged with stereotype "BreakingChange".
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateBreakingChangesReport;

  /**
   * Title of the breaking changes report.
   */
  @Parameter(required = false, defaultValue = "Planned Breaking Changes")
  private String breakingChangesReportName;

  /**
   * Name of the file that contains the breaking changes report. The file extension will be chosen based on the report
   * format.
   */
  @Parameter(required = false, defaultValue = "Breaking_Changes")
  private String breakingChangesReportFileName;

  /**
   * Switch defines if for breaking changes report content should be grouped by package.
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean breakingChangesReportGroupByPackage;

  /**
   * Switch enables the generation of a migration report about the model parts which are configured to be processed. The
   * migration report is based an model elements that are tagged with stereotype "BreakingChange" or "JEAFDeprecated".
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateMigrationReport;

  /**
   * Name of the file that contains the migration changes report. The file extension will be chosen based on the report
   * format.
   */
  @Parameter(required = false, defaultValue = "Migration_Report")
  private String migrationReportFileName;

  /**
   * Switch enables the generation of a REST / OpenAPI deprecation report about the model parts which are configured to
   * be processed.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateRESTDeprecationReport;

  /**
   * Title of the REST deprecation report.
   */
  @Parameter(required = false, defaultValue = "REST Deprecation Report")
  private String restDeprecationReportName;

  /**
   * Name of the file that contains the REST deprecation report. The file extension will be chosen based on the report
   * format.
   */
  @Parameter(required = false, defaultValue = "REST_Deprecation_Report")
  private String restDeprecationReportFileName;

  /**
   * Switch enables the generation of a Java deprecation report about the model parts which are configured to be
   * processed.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateJavaDeprecationReport;

  /**
   * Title of the Java deprecation report.
   */
  @Parameter(required = false, defaultValue = "Java Deprecation Report")
  private String javaDeprecationReportName;

  /**
   * Name of the file that contains the Java deprecation report. The file extension will be chosen based on the report
   * format.
   */
  @Parameter(required = false, defaultValue = "Java_Deprecation_Report")
  private String javaDeprecationReportFileName;

  /**
   * Parameter defines the format of the deprecation report. Supported formats are <code>MARKDOWN</code>,
   * <code>HTML</code> and <code>XML</code>.
   */
  @Parameter(required = false, defaultValue = "MARKDOWN")
  private ReportFormat deprecationReportFormat;

  /**
   * Switch enables the generation of a ToDo report about the model parts which are configured to be processed.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateToDoReport;

  /**
   * Title of the ToDo report.
   */
  @Parameter(required = false, defaultValue = "ToDo Report")
  private String toDoReportName;

  /**
   * Name of the file that contains the Java deprecation report. The file extension will be chosen based on the report
   * format.
   */
  @Parameter(required = false, defaultValue = "ToDo_Report")
  private String toDoReportFileName;

  /**
   * Switch defines if for ToDo report content should be grouped by package.
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean groupToDoReportByPackage;

  /**
   * Parameter defines the format of the ToDo report. Supported formats are <code>MARKDOWN</code>, <code>HTML</code> and
   * <code>XML</code>.
   */
  @Parameter(required = false, defaultValue = "MARKDOWN")
  private ReportFormat toDoReportFormat;

  /**
   * Switch enables the generation of a security roles report about the model parts which are configured to be
   * processed.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateSecurityRolesReport;

  /**
   * Title of the security roles report.
   */
  @Parameter(required = false, defaultValue = "Security Roles Report")
  private String securityRolesReportName;

  /**
   * Name of the file that contains the security roles report. The file extension will be chosen based on the report
   * format.
   */
  @Parameter(required = false, defaultValue = "Security_Roles_Report")
  private String securityRolesReportFileName;

  /**
   * Parameter defines the format of the security roles report. Supported formats are <code>MARKDOWN</code>,
   * <code>HTML</code> and <code>XML</code>.
   */
  @Parameter(required = false, defaultValue = "MARKDOWN")
  private ReportFormat securityRolesReportFormat;

  /**
   * Switch can be used to list all unsecured REST endpoints in security report.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean listUnsecuredRESTEndpoints;

  /**
   * Switch defines whether an OpenAPI specification should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateOpenAPISpec;

  /**
   * Switch defines if when an OpenAPI specification is generated then also its dependent specification should be
   * generated independent of the generator white list.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateDependentOpenAPISpecs;

  /**
   * Switch defines if dependencies from a OpenAPI specification to another one should be treated as transitive or not.
   * By default only explicit dependencies are taken into account.
   *
   * However, this is a contradiction to e.g. to Maven where dependencies are always transitive. If you want JEAF
   * Generator to do so as well then you need to set this switch to <code>true</code>.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean useTransitiveOpenAPIDependencies;

  /**
   * By default JEAF Generator runs a dependency check for OpenAPI specifications to ensure that all types that are
   * referenced from another OpenAPI spec can be resolved. If you want to disable these checks for whatever reason you
   * can set this switch to <code>true</code>.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean disableOpenAPIDependencyChecks;

  /**
   * Switch defines if a generated OpenAPI specification should be validated.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean validateOpenAPISpec;

  /**
   * Switch defines if during the validation process for OpenAPI specs not only the spec file itself but also all
   * referenced files should be validated. By default this is enabled to ensure a valid chain of OpenAPI specs.<br>
   * <br>
   * However, this also requires that not only the generated OpenAPI spec but also all directly and indirectly
   * referenced ones are available on the file system for validation. Due to that it is possible to disable check of
   * referenced spec files.
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean validateReferencedOpenAPISpecs;

  /**
   * Regular expression (see {@link java.util.regex.Pattern}) to exclude files from OpenAPI validation. All YAML files
   * in <code>resourceGenDirectory</code> are validated as OpenAPI specifications. If other YAML files are generated
   * into the same directory (e.g. by custom templates) they can be excluded by this parameter. The expression has to
   * match the complete file name (without directory), e.g. <code>.*-nam\.ya?ml</code>. By default no file is excluded.
   */
  @Parameter(required = false)
  private String openAPIValidationExcludePattern;

  /**
   * Filter based on <code>openAPIValidationExcludePattern</code>, created when the configuration is checked.
   */
  private ExcludeFileFilter openAPIValidationFilter;

  /**
   * Parameter defines which OpenAPI version is used when generating OpenAPI specifications. As there are breaking
   * changes between OpenAPI 3.0 and 3.1 unfortunately it is required to define that as part of the Maven build.
   * Depending on the OpenAPI version different checks on the model have to be applied. <br>
   * <br>
   * Breaking changes between OpenAPI 3.0 and 3.1 are described here:
   * <a href="https://www.openapis.org/blog/2021/02/16/migrating-from-openapi-3-0-to-3-1-0"> Migrating from OpenAPI 3.0
   * to 3.1.0</a>
   */
  @Parameter(required = false)
  private OpenAPIVersion openAPIVersion = OpenAPIVersion.OPEN_API_3_1;

  /**
   * Parameter can be used to explicitly set the version info inside the OpenAPI specification info section. The
   * parameter is only used if the version is not set explicitly in the UMM model. If the version is neither set in the
   * UML model nor using this parameter then the Maven project version will be used.
   */
  @Parameter(required = false)
  private String openAPISpecVersionInfo = "";

  /**
   * Parameter contains the fully qualified name of all validation groups that should be active during OpenAPI
   * generation. Validation groups are a mechanism that can be used to implement version specific constraints in OpenAPI
   * as well as in Java.
   *
   * Multiple entries have to be separated by <code>","</code>.
   */
  @Parameter(required = false)
  private String activeOpenAPIValidationGroups = "";

  @Parameter(required = false, defaultValue = "*.yaml,*.yml")
  private List<String> openAPIExtensions = new ArrayList<>();

  @Parameter(required = false)
  private List<Dependency> openAPISpecDependencies = new ArrayList<>();

  /**
   * Parameter can be used to define a default path for the location of OpenAPI specification in case that they are
   * referenced from another OpenAPI spec. Settings this parameter is equivalent to setting
   * <code>OpenAPISpecReference.location</code>. Default location will only be used in case that nothing is defined in
   * the UML model explicitly. The location is put in front of the file name of the referenced spec, a missing
   * <code>/</code> at its end is added (e.g. <code>../shared-specs</code> becomes <code>../shared-specs/</code>).
   */
  @Parameter(required = false)
  private String openAPISpecReferenceDefaultLocation = "";

  /**
   * Switch defines whether YAML 1.1 compatibility mode for OpenAPI should be enabled. In YAML 1.1 there is a big
   * difference compared to YAML 1.2 when it comes to boolean values. In YAML 1.1 besides <code>true</code> and
   * <code>false</code> also <code>yes</code>, <code>no</code>, <code>y</code>, <code>n</code>, <code>on</code> and
   * <code>off</code> are treated as boolean values. This might lead to ugly situation when tools or applications are
   * still working with YAML 1.1 based parsers. To prevent such trouble it is possible to tell JEAF generator that in
   * such cases these values should be quoted.
   *
   * @see <a href=
   * "https://stackoverflow.com/questions/61157594/why-does-swagger-codegen-convert-an-on-off-string-enum-to-true-false">https://stackoverflow.com/questions/61157594/why-does-swagger-codegen-convert-an-on-off-string-enum-to-true-false<a/>
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean enableYAML11Compatibility;

  /**
   * Configuration parameter allows to define the YAML multi line comment style that is used within the generated
   * OpenAPI specification. For further information about the various options please refer to:
   * <a href="https://yaml-multiline.info/">https://yaml-multiline.info/</a> <br/>
   * <br/>
   * By default <code>'|'</code> is used which means that new lines will be kept and that there will be a single new
   * line at the end of each comment.
   *
   * @see <a href="https://yaml-multiline.info/">https://yaml-multiline.info/</a>
   */
  @Parameter(required = false, defaultValue = "|")
  private String openAPICommentStyle;

  /**
   * Configuration parameter allows to define an explicit quotation character for literals in OpenAPI specifications.
   *
   * By default no quotation is used.
   */
  @Parameter(required = false, defaultValue = "")
  private String openAPILiteralQuotationCharacter = "";

  /**
   * Configuration parameter allows to define an explicit quotation character for example values in OpenAPI
   * specifications.
   *
   * By default no quotation is used.
   *
   * Please be aware that quoting examples is not necessary except for rare cases. So instead of enabling it in general
   * it's recommended to use quotes only in cases were it is really required.
   */
  @Parameter(required = false, defaultValue = "")
  private String openAPIExampleQuotationCharacter = "";

  /**
   * Switch can be used to suppress technical http headers in generated Java code.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean suppressTechnicalHeaders;

  /**
   * Configuration parameter can be used to define the OpenAPI contact name. The provided value will only be used if
   * none is explicitly defined in the UML model.
   */
  @Parameter(required = false)
  private String openAPIContactName = "";

  /**
   * Configuration parameter can be used to define the OpenAPI contact URL. The provided value will only be used if none
   * is explicitly defined in the UML model.
   */
  @Parameter(required = false)
  private String openAPIContactURL = "";

  /**
   * Configuration parameter can be used to define the OpenAPI contact email. The provided value will only be used if
   * none is explicitly defined in the UML model.
   */
  @Parameter(required = false)
  private String openAPIContactEmail = "";

  /**
   * Configuration parameter can be used to define the OpenAPI license name. The provided value will only be used if
   * none is explicitly defined in the UML model.
   */
  @Parameter(required = false)
  private String openAPILicenseName = "";

  /**
   * Configuration parameter can be used to define the OpenAPI license URL. The provided value will only be used if none
   * is explicitly defined in the UML model.
   */
  @Parameter(required = false)
  private String openAPILicenseURL = "";

  /**
   * Configuration parameter can be used to define the OpenAPI terms of use URL. The provided value will only be used if
   * none is explicitly defined in the UML model.
   */
  @Parameter(required = false)
  private String openAPITermsOfUseURL = "";

  /**
   * This parameter can be used to define a namespace for a set of OpenAPI specifications. OpenAPI itself does not
   * provide a built-in concept of namespaces. For a given namespace, JEAF Generator ensures that all schema element
   * names are unique within that scope.<br/>
   * <br/>
   * This is particularly useful when the generated OpenAPI specifications are consumed by code generation tools other
   * than the JEAF Generator. Many code generators do not support assigning separate packages when working with multiple
   * OpenAPI specifications. In such scenarios, it is essential that all schema elements have unique names to avoid
   * naming conflicts during code generation.<br/>
   * <br/>
   * The name space can be build by one of more package name. Multiple packages have to be separated by ";"<br/>
   * <br/>
   * <b>Example:</b>
   * <ul>
   * <li><code>&lt;openAPINamespacePackages&gt;com.anaptecs.jeaf.junit;com.anaptecs.jeaf.spring&lt;/openAPINamespacePackages&gt;</code></li>
   * </ul>
   */
  @Parameter(required = false)
  private String openAPINamespacePackages = "";

  /**
   * OpenAPI standard defines that for whatever reason some header fields should not be mentioned in the OpenAPI
   * specification e.g. 'Authorization' header. However from an overall perspective it still might make sense to
   * explicitly show the for better documentation purposes. This can be done by setting this property to
   * <code>true</code>
   *
   * @see <a href=
   * "https://github.com/OAI/OpenAPI-Specification/blob/main/versions/3.0.3.md#parameterObject">https://github.com/OAI/OpenAPI-Specification/blob/main/versions/3.0.3.md#parameterObject</>
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean addIgnoredHeadersToOpenAPISpec;

  /**
   * Switch defines whether JAX-RS annotations should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateJAXRSAnnotations;

  /**
   * Switch defines whether Jackson annotations for JSON serialization should be generated or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateJacksonAnnotations;

  /**
   * Parameter can be used to define for which Jackson versions annotations, serializers, modules etc. should be
   * generated.
   *
   * By default only code for Jackson 2 will be generated. Please be aware that it is possible to generate code for
   * Jackson 2 and 3 within the same Maven module.
   */
  @Parameter(required = false, defaultValue = "JACKSON_2")
  private List<JacksonVersion> jacksonVersions = new ArrayList<JacksonVersion>();

  /**
   * Parameter can be used to define a suffix for generated Jackson 2 specific classes.<br>
   * <br>
   * In order to ensure backward compatibility with current generated code for Jackson 2 there is no suffix by
   * default.<br>
   * <br>
   * Please be aware that in case that you want to use Jackson 2 and 3 in parallel for at least one of them a suffix or
   * sub-package needs to be defined.<br>
   * <br>
   * Please also see:
   * <ul>
   * <li>{@link #jackson2Suffix}</li>
   * <li>{@link #jackson2Subpackage}</li>
   * <li>{@link #jackson3Suffix}</li>
   * <li>{@link #jackson3Subpackage}</li>
   * </ul>
   */
  @Parameter(required = false, defaultValue = " ")
  private String jackson2Suffix;

  /**
   * Parameter can be used to define a sub package where all Jackson 2 specific classes will be located.<br>
   * <br>
   * Please be aware that in case that you want to use Jackson 2 and 3 in parallel for at least one of them a suffix or
   * sub package needs to be defined.<br>
   * <br>
   * Please also see:
   * <ul>
   * <li>{@link #jackson2Suffix}</li>
   * <li>{@link #jackson2Subpackage}</li>
   * <li>{@link #jackson3Suffix}</li>
   * <li>{@link #jackson3Subpackage}</li>
   * </ul>
   */
  @Parameter(required = false, defaultValue = " ")
  private String jackson2Subpackage;

  /**
   * Parameter can be used to define a suffix for generated Jackson 3 specific classes.<br>
   * <br>
   * By default no suffix is used as suffix.<br>
   * <br>
   * Please be aware that in case that you want to use Jackson 2 and 3 in parallel for at least one of them a suffix or
   * sub-package needs to be defined.<br>
   * <br>
   * Please also see:
   * <ul>
   * <li>{@link #jackson2Suffix}</li>
   * <li>{@link #jackson2Subpackage}</li>
   * <li>{@link #jackson3Suffix}</li>
   * <li>{@link #jackson3Subpackage}</li>
   * </ul>
   */
  @Parameter(required = false, defaultValue = " ")
  private String jackson3Suffix;

  /**
   * Parameter can be used to define a sub package where all Jackson 2 specific classes will be located.<br>
   * <br>
   * Please be aware that in case that you want to use Jackson 2 and 3 in parallel for at least one of them a suffix or
   * sub-package needs to be defined.<br>
   * <br>
   * Please also see:
   * <ul>
   * <li>{@link #jackson2Suffix}</li>
   * <li>{@link #jackson2Subpackage}</li>
   * <li>{@link #jackson3Suffix}</li>
   * <li>{@link #jackson3Subpackage}</li>
   * </ul>
   */
  @Parameter(required = false, defaultValue = " ")
  private String jackson3Subpackage;

  /**
   * Switch is used to generate @JsonAutoDetect annotation directly on generated classes. This annotation is required
   * for proper JSON serialization of POJOs and ServiceObjects. However, by default it is assumed that this
   * configuration is done on the Jackson ObjectMapperFactory. If you prefer to have it directly on the generated
   * classes for whatever reason then you need to set this parameter to <code>true</code>.
   *
   * This switch only is active in combination with {@link #generateJacksonAnnotations}.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateJSONAutoDetectAnnotationOnClass;

  /**
   * Switch can be used to add @JsonSetter annotation on every set operation of a builder.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateJsonSetterAnnotationOnBuilderOperations;

  /**
   * Switch defines if Java Validation Annotation @Valid will be generated for all generated POJO, ServiceObjects,
   * DomainObject and PersistentObjects even in cases when it is not defined in the UML model.
   */
  @Deprecated
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidAnnotationForClasses;

  /**
   * Switch defines if Java Validation Annotation @Valid will be generated for all references to POJOs, ServiceObjects,
   * DomainObjects and PersistentObjects even in cases when it is not defined in the UML model.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidAnnotationForAssociations;

  /**
   * Switch defines whether Java Validation Annotations should not only be generated for explicitly modeled annotations
   * but also from multiplicity of modeled attributes.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidationAnnotationsForAttributesFromMultiplicity;

  /**
   * Switch defines whether Java Validation Annotations should be generated on the get operation for derived properties.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidationAnnotationsForDerivedProperties;

  /**
   * Switch defines whether Java Validation Annotations should not only be generated for explicitly modeled annotations
   * but also from multiplicity based on parameters operations.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidationAnnotationsForOperationParametersFromMultiplicity;

  /**
   * Switch defines whether Java Validation Annotations should not only be generated for explicitly modeled annotations
   * but also from multiplicity based on parameters of service operations.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidationAnnotationsForServiceOperationParametersFromMultiplicity;

  /**
   * Switch defines whether Java Validation Annotations should not only be generated for explicitly modeled annotations
   * but also from multiplicity of modeled associations.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidationAnnotationsForAssociationsFromMultiplicity;

  /**
   * Switch defines whether Java Validation Annotations should be generated also for the properties of builders. By
   * default this is not the case.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValidationAnnotationsForBuilderProperties;

  /**
   * Switch defines if object validation should be generated in build() operation of the class builder. If it is enabled
   * then the generated code will have a dependency on one of the following artifacts:
   * <p/>
   * <b>Spring Boot:</b>
   *
   * <pre>
   *    &#60;dependency>
   *        &#60;groupId>com.anaptecs.jeaf.validation&#60;/groupId>
   *        &#60;artifactId>jeaf-validation-api-spring&#60;/artifactId>
   *        &#60;version>${1.6.0 or higher}&#60;/version>
   *    &#60;/dependency><br/>
   * </pre>
   *
   * <b>JEAF:</b>
   *
   * <pre>
   *    &#60;dependency>
   *        &#60;groupId>com.anaptecs.jeaf.validation&#60;/groupId>
   *        &#60;artifactId>jeaf-validation-api-service-provider&#60;/artifactId>
   *        &#60;version>${1.6.0 or higher}&#60;/version>
   *    &#60;/dependency><br/>
   * </pre>
   *
   * Depending on the implementation of class <code>com.anaptecs.jeaf.validation.api.ValidationExecutor</code> if might
   * still be possible to disable / enable request validation without changing the code.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateObjectValidationInBuilder;

  /**
   * Parameter defines if generated code for JSON serialization should be SemVer compliant or not.
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean enableSemVerForJSON;

  /**
   * Parameter can be used to configure the default behavior for unknown subtypes in Jackson deserialization. This value
   * provided her will be used as soon as no specific behavior is defined for a class in the UML model, what most likely
   * will be the default.<br/>
   * <br/>
   * This information is only relevant during Jackson deserialization when no explicit type mapping is available for the
   * detected type. A typical scenario is when the client and server use different versions of the same API and a new
   * class has been introduced into an existing class hierarchy.<br/>
   * <br/>
   * In addition to this tag here, it is also possible to control behavior using stereotype
   * <code>«JSONDefaultImpl»</code> and tagged value <code>ignoreUnknownSubtypes</code> from stereotypes
   * <code>«POJO»</code> / <code>«ServiceObject»</code>.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean ignoreUnknownSubtypesDefault;

  /**
   * Parameter defines if JSON serializers should be generated.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateJSONSerializers;

  /**
   * When working with soft links in your UML model then you can define there that a custom generic type should be used
   * for the soft link. The concrete java type (its fully qualified class name) that should be used can be defined
   * through this parameter.
   */
  @Parameter(required = false)
  private String javaGenericSoftLinkType = "";

  /**
   * When working with soft links in your UML model then you can define there that a custom generic type should be used
   * for the soft link. The concrete OpenAPI type that should be used can be defined through this parameter.
   * <p/>
   * In case that the parameter is not defined then it is assumed that the softlink is a string type in OpenAPI.
   * <p/>
   * In case that the type is defined within the same OpenAPI spec then local naming should be used. If type is defined
   * within another OpenAPI spec the standard naming for external types should be used.
   * <p/>
   * <b>Examples:</b>
   * <li><code>#/components/schemas/Softlink</code></li>
   * <li><code>../base/product-base.yml#/components/schemas/Softlink</code></li>
   */
  @Parameter(required = false)
  private String openAPIGenericSoftLinkType = "";

  /**
   * When working with soft links it might be a requirement to append a suffix to the name of a property from the UML
   * model. This can be done using this configuration parameter.
   */
  @Parameter(required = false)
  private String softLinkSuffix = "";

  /**
   * Switch can be used to define if a soft link suffix should be used when for generated Java code.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean useSoftLinkSuffixInJava;

  /**
   * Switch can be used to define if a soft link suffix should be used in OpenAPI.
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean useSoftLinkSuffixInOpenAPI;

  /**
   * Parameter can be used to suppress link to model element in generated OpenAPI specification. By default fully
   * qualified name of the type is added as comment above the type definition.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean suppressClassNameCommentInOpenAPISpec;

  /**
   * Parameter can be used to suppress nullable information in generated OpenAPI specs if it is not required
   * (<code>nullable = true</code> is default).
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean suppressNotRequiredNullableInOpenAPISpec;

  /**
   * Parameter defines if constants for the name of attributes of POJOs, Service Objects, Query Objects, Domain Objects
   * or Persistent Objects should be generated or not..
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean generateConstantsForAttributeNames;

  /**
   * Parameter can be used to define a list of warning that should be suppressed in the generated code. This will lead
   * to annotation @SuppressWarnings for the defined warnings
   */
  @Parameter(required = false)
  private List<String> suppressWarnings = new ArrayList<>();

  /**
   * Parameter can be used to suppress all warnings in generated code (@SuppressWarnings("all")). It's strongly
   * recommended to not use this feature ;-)
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean suppressAllWarnings;

  /**
   * Parameter can be used to add @Generated annotation to generated code.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean addGeneratedAnnotation;

  /**
   * Parameter can be used to also add timestamp of code generation to the @Generated annotation. Parameter is only
   * relevant if <code>addGeneratorAnnotation</code> is set to <code>true</code>.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean addGenerationTimestamp;

  /**
   * Parameter can be used to also add the defined comment of code generation to the @Generated annotation. Parameter is
   * only relevant if <code>addGeneratorAnnotation</code> is set to <code>true</code>.
   */
  @Parameter(required = false)
  private String generationComment = "";

  /**
   * Parameter can be used to add documentation annotations for stereotypes
   * <code>Alias, Example, BreakingChange, JEAFDeprecated</code> and <code>ToDo</code> to generated Java code.
   *
   * Using configuration parameters {@link #aliasAnnotationClassName}, {@link #exampleAnnotationClassName},
   * {@link #breakingChangeNoticeAnnotationClassName}, {@link #deprecationNoticeAnnotationClassName},
   * {@link #toDoAnnotationClassName} and {@link #toDoTypeClassName} it is possible to define the used annotation types.
   * <br/>
   * <br/>
   * By default types from Maven artifact <code>com.anaptecs.jeaf.generator:jeaf-generator-annotations</code> are used.
   * That's why a dependency on this artifact is required if this switch is enabled and default types will be used.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean addDocumentationAnnotations;

  /**
   * Parameter can be used to define the annotation class that should be used for stereotype <code>Alias</code>.<br/>
   * <br/>
   * By default type from Maven artifact <code>com.anaptecs.jeaf.generator:jeaf-generator-annotations</code> are used.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.generator.annotations.Alias")
  private String aliasAnnotationClassName;

  /**
   * Parameter can be used to define the annotation class that should be used for stereotype <code>Example</code>.<br/>
   * <br/>
   * By default type from Maven artifact <code>com.anaptecs.jeaf.generator:jeaf-generator-annotations</code> are used.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.generator.annotations.Example")
  private String exampleAnnotationClassName;

  /**
   * Parameter can be used to define the annotation class that should be used for stereotype
   * <code>BreakingChange</code>.<br/>
   * <br/>
   * By default type from Maven artifact <code>com.anaptecs.jeaf.generator:jeaf-generator-annotations</code> are used.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.generator.annotations.BreakingChangeNotice")
  private String breakingChangeNoticeAnnotationClassName;

  /**
   * Parameter can be used to define the annotation class that should be used for stereotype
   * <code>JEAFDeprecated</code>.<br/>
   * <br/>
   * By default type from Maven artifact <code>com.anaptecs.jeaf.generator:jeaf-generator-annotations</code> are used.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.generator.annotations.DeprecationNotice")
  private String deprecationNoticeAnnotationClassName;

  /**
   * Parameter can be used to define the annotation class that should be used for stereotype <code>ToDo</code>.<br/>
   * <br/>
   * By default type from Maven artifact <code>com.anaptecs.jeaf.generator:jeaf-generator-annotations</code> are used.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.generator.annotations.ToDo")
  private String toDoAnnotationClassName;

  /**
   * Parameter can be used to define the enumeration that should be used for <code>ToDoType</code>.<br/>
   * <br/>
   * By default type from Maven artifact <code>com.anaptecs.jeaf.generator:jeaf-generator-annotations</code> are used.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf.generator.annotations.ToDoType")
  private String toDoTypeClassName;

  /**
   * Parameter can be used to define the target runtime environment for which code should be generated. Currently JEAF
   * and Spring are supported. Valid values are (case-sensitive): "JEAF", "JAVA" and "SPRING"
   */
  @Parameter(required = false, defaultValue = "JEAF")
  private TargetRuntime targetRuntime;

  /**
   * REST Library that is the target for code generation. Depending on the target runtime either JAX-RS (Java and JEAF)
   * or SPRING_WEB_MVC (Spring) is used as default.
   *
   * Supported values are (case sensitive): JAX_RS, SPRING_WEB_MVC
   */
  @Parameter(required = false)
  private RESTLibrary restLibrary;

  /**
   * Parameter can be used to define the default http status code that should be used when REST requests are successful.
   * By default 200 ("OK") is used. This value will only be used if there is no explicit status code defined on the
   * RESTOperation.
   */
  @Parameter(required = false, defaultValue = "200")
  private String restDefaultSuccessStatusCode;

  /**
   * Parameter can be used to define the default http status code that should be used when REST requests are successful
   * for operations with return type void. By default 204 ("NO_CONTENT") is used. This value will only be used if there
   * is no explicit status code defined on the RESTOperation.
   */
  @Parameter(required = false, defaultValue = "204")
  private String restDefaultVoidStatusCode;

  /**
   * Switch defines if an <code>of(...)</code> operation should be generated for POJOs or ServiceObjects. This switch
   * does not have any impact on so called OpenAPI Data Type. POJOs / ServiceObjects that are also modeled to be an Data
   * Type will not have an <code>of(...)</code> operation. Instead please use configured parameter
   * {@link #generateOfOperationForOpenAPIDataType}.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateOfOperation;

  /**
   * Switch defines if an <code>of(...)</code> operation should be generated for OpenAPI Data Types. This switch does
   * not have any impact on so standard POJOs / ServiceObjects. For them no <code>of(...)</code> operation will be
   * generated. Instead please use configured parameter {@link #generateOfOperation}.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateOfOperationForOpenAPIDataType;

  /**
   * Switch defines whether for the Java representation of OpenAPI Data Types as valueOf method should be generated or
   * not.
   *
   * If this is required depends on the framework that is used for your REST implementation. Currently (Spring Boot
   * 2.7.* and Jersey 2.35) it is only required in case of Jersey. Default Spring Boot REST implementation does not
   * require that.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateValueOfForOpenAPIDataTypes;

  /**
   * Switch defines whether a message constants should be generated from resource files or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateMessageConstants;

  /**
   * Switch defines whether the generated set methods for one-to-many associations should be public or not.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generatePublicSettersForAssociations;

  /**
   * Switch defines whether the generated set methods for to-one associations has checks for null values of parameters.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateNullChecksForToOneAssociations;

  /**
   * Switch defines if only the public view of POJO's or ServiceObjects should be generated. This will lead to generated
   * classes where some internal structures of a POJO / ServiceObject will be hidden to the outside world.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generatePublicObjectView;

  /**
   * Switch defines if arrays should only be generated for primitive types.
   *
   * By default arrays are generated for every type if it is modeled as property and not as association.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean useArraysOnlyForPrimitives;

  /**
   * Switch can be used to disable generation of save copy of collections inside builders. By default, in builders there
   * collections will be copied to strictly ensure that internal data structures of an object can not be edited from
   * outside. However, this behavior also leads to additional garbage. Using this switch it is possible to disable the
   * save copy mechanism for collections inside setters for collections.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean disableSaveCopyOfCollectionsInBuilders;

  /**
   * Switch defines whether generated methods dealing with any kind of collections must ensure that the internal state
   * of an object can not be modified by accident. This will lead to get method that make use of
   * Collections.unmodifiableCollection(...). Builders that receive a collection as input will copy their content. This
   * is the default behavior of JEAF Generator.
   *
   * If this parameter is set to <code>true</code> then this means that collections returned from a get method may also
   * be modified from the outside.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean disableImmutabilityOfCollections;

  /**
   * Switch defines whether generated methods dealing with arrays must ensure that the internal state of an object can
   * not be modified by accident. This will lead to System.arraycopy(...) in get methods. Builders that receive an array
   * as input will copy their content. This is the default behavior of JEAF Generator.
   *
   * If this parameter is set to <code>true</code> then this means that arrays return from get method can directly be
   * modified and this will also impact the state of the object were the array belongs to.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean disableImmutabilityOfArrays;

  /**
   * Switch defines whether generated methods dealing with byte arrays must ensure that the internal state of an object
   * can not be modified by accident. This will lead to System.arraycopy(...) in get methods. Builders that receive an
   * array as input will copy their content. This is the default behavior of JEAF Generator.
   *
   * If this parameter is set to <code>true</code> then this means that arrays return from get method can directly be
   * modified and this will also impact the state of the object were the array belongs to.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean disableImmutabilityOfBinaryData;

  /**
   * Switch defines if a detailed toString() method should be generated for POJOs, ServiceObjects and DomainObjects.
   * "Detailed" here means that besides the attributes of an class also references to other objects and arrays with be
   * present in result of toString().
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean enableDetailedToStringMethod;

  /**
   * Switch enables the JEAF Generator legacy style for builder pattern in generated code. If the flag is enabled then
   * static builder methods will also be generated on the builder class itself no only on its surrounding class.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean enableLegacyBuilderStyle;

  /**
   * Switch enables usage of so called generic builder pattern, which solves several problems especially in the area of
   * inheritance and builders.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean useGenericBuilderPattern;

  /**
   * Switch enables that JEAF Generator generates a builder(...) method that directly contains all mandatory fields.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateBuilderWithAllMandatoryFields;

  /**
   * Switch can be used to enforce that for optional primitive properties / parameters an explicit default value is
   * defined in the UML model.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean enforceExplicitDefaultValueForOptionalPrimitives;

  /**
   * Switch defines if errors during code generation should break the build. This feature is mainly intended for test
   * purposes of JEAF Generator itself.
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean breakBuildOnGeneratorError;

  /**
   * Name of the row within which the OID / primary key will be stored. If the property is not set "OID" will be used as
   * default.
   */
  @Parameter(required = false, defaultValue = "OID")
  private String peristentObjectsOIDRowName;

  /**
   * Name of the row within which the version label of the object will be stored. The version label is used to determine
   * optimistic lock conflicts. If the property is not set "VERSION" will be used as default.
   */
  @Parameter(required = false, defaultValue = "VERSION")
  private String peristentObjectsVersionLabelRowName;

  /**
   * Company information for header of generated files.
   */
  @Parameter(required = false, defaultValue = "Please add organization file header")
  private String fileHeaderCompany;

  /**
   * Author information for header of generated files.
   */
  @Parameter(required = false, defaultValue = "JEAF Generator")
  private String fileHeaderAuthor;

  /**
   * Copyright information for header of generated files.
   */
  @Parameter(required = false, defaultValue = "All rights reserved.")
  private String fileHeaderCopyright;

  /**
   * Version information for header of generated files.
   */
  @Parameter(required = false, defaultValue = "1.0")
  private String fileHeaderVersion;

  /**
   * Parameter can be used to disable formatting of generated sources and resources in general.
   */
  @Parameter(required = false, defaultValue = "false")
  private boolean disableFormatting;

  /**
   * Parameter can be used to disable formatting of generated sources only.
   */
  @Parameter(required = false, defaultValue = "false")
  private boolean disableSourceFormatting;

  /**
   * Parameter can be be used to disable formatting of <code>src</code> directory, which by default will be formatted.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean disableSrcDirFormatting;

  /**
   * Line ending of all generated files and of formatted Java files: <code>LF</code> (default), <code>CRLF</code> or
   * <code>AUTO</code> for the line ending of the operating system on which JEAF Generator is executed.
   */
  @Parameter(required = false, defaultValue = "LF")
  private LineEnding lineEnding;

  /**
   * Parameter can be used to disable formatting of generated resources only.
   */
  @Parameter(required = false, defaultValue = "false")
  private boolean disableResourceFormatting;

  /**
   * Reference to the file that contains the code style definition for Java code. If it is not defined then the default
   * code style will be used.
   */
  @Parameter(required = false, defaultValue = "anaptecs_code_guideline.xml")
  private String javaFormatterStyleFile;

  /**
   * Reference to the file that contains the code style definition for XML. If it is not defined then the default code
   * style will be used.
   */
  @Parameter(required = false, defaultValue = "anaptecs_xml_style.properties")
  private String xmlFormatterStyleFile;

  /**
   * Parameter defines if unused imports in generated code should be removed or not. Except for cases when you run into
   * problems there is no reason to disable this feature. This feature can only be enabled if formatting of sources is
   * enabled.
   */
  @Parameter(required = false, defaultValue = "true")
  private boolean removeUnusedImports;

  /**
   * Parameter defines the grouping and sorting of Java import statements.
   */
  @Parameter(required = false, defaultValue = "java.,javax.,org.,com.")
  private String importGroups;

  /**
   * Parameter defines the grouping and sorting of static Java import statements.
   */
  @Parameter(required = false, defaultValue = "java,*")
  private String staticImportGroups;

  /********************************************************************************************************************
   * Configuration parameters for Maven project generation. *
   ********************************************************************************************************************/

  /**
   * Parameter can be used to activate generation of Maven project structures.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateMavenProjectStructure;

  @Parameter(required = false, defaultValue = "false")
  private Boolean generateGeneratorProjectParentPOM;

  /**
   * Switch can be used to tell JEAF Generator in case of Maven project generation that this is the initial creation.
   *
   * In this case several information can not be read from an already existing POM but need to be taken from default
   * values and / or explicitly provided parameters.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean initialProjectGeneration;

  /**
   * Parameter can be used to define the output directory for the generated POM files in case of an initial Maven
   * project creation.
   *
   * By default, the Maven projects structure will be created in directory: <code>./temp/{ARTIFACT_ID}</code>
   */
  @Parameter(required = false, defaultValue = "")
  private String initialOutputDirectory;

  /**
   * Parameter can be used to define a naming pattern for Maven projects.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectNamePattern;

  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectDescriptionPattern;

  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectURLPattern;

  /**
   * This parameter can be used to define the pattern that is applied to determine the group ID of a Maven project if
   * none is explicitly specified in the UML model.
   *
   * By default, the fully qualified name of the package in which the Maven project is located within the UML model is
   * used as the group ID.
   */
  @Parameter(required = false, defaultValue = "$[PROJECT_PACKAGE_NAME_FQN]")
  private String mavenGroupIdPattern;

  /**
   * This parameter can be used to define the pattern that is applied to determine the artifact ID of a Maven project if
   * none is explicitly specified in the UML model.
   *
   * By default, the artifact name from the UML model, adjusted to comply with Maven naming conventions, will be used.
   */
  @Parameter(required = false, defaultValue = "$[PROJECT_NAME_MAVEN]")
  private String mavenArtifactIdPattern;

  /**
   * This parameter can be used to define a pattern that is applied to determine the SCM path of a Maven project if none
   * is explicitly specified in the UML model.
   *
   * By default, no pattern is defined.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenScmPathPattern;

  /**
   * This parameter can be used to define a pattern that determines the names of version properties in generated POM
   * files.
   *
   * By default, <code>[ARTIFACT_ID].version</code> is used. For example, this results in a version property
   * <code>&lt;jeaf-timetable-demo-api.version&gt;</code> for an artifact with the ID *
   * <code>jeaf-timetable-demo-api</code>.
   */
  @Parameter(required = false, defaultValue = "$[PROJECT_ARTIFACT_ID].version")
  private String mavenVersionPropertyNamePattern;

  /**
   * This parameter can be used to define the default version number for an artifact if none can be resolved.
   *
   * By default, `<code>0.1.0-SNAPSHOT</code>` is used.
   */
  @Parameter(required = false, defaultValue = "0.1.0-SNAPSHOT")
  private String mavenArtifactDefaultVersion;

  /**
   * This parameter can be used to define the default archetype when a Maven project is created.
   *
   * By default, archetype <code>SERVICE_MODEL</code> is used.
   */
  @Parameter(required = false, defaultValue = "SERVICE_MODEL")
  private ProjectArchetype mavenProjectDefaultArchetype;

  /**
   * This parameter can be used to the define the UML package in the generated POM file when generating an initial Maven
   * project
   *
   * By default, no package is set.
   *
   * @see #initialProjectGeneration
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectUMLPackage;

  /**
   * This parameter defines the default source from which the coordinates of the UML model should be derived. It will be
   * applied when no explicit configuration is provided for a Maven project within the UML model.
   *
   * By default, the value <code>USE_PARENT_OR_OWN</code> is used.
   *
   */
  @Parameter(required = false, defaultValue = "USE_PARENT_OR_OWN")
  private UMLCoordinatesSourceType defaultUMLCoordinatesSource;

  /**
   * This parameter can be used to define the default value for the parent group ID. This value will be applied if a
   * Maven project does not define its parent POM in the UML model and the property #mavenProjectUseDefaultParent is set
   * to <code>true</code>.
   *
   * By default, the group ID of the JEAF Generator Project Parent POM is used.
   */
  @Parameter(required = false, defaultValue = "com.anaptecs.jeaf")
  private String mavenProjectDefaultParentGroupId;

  /**
   * This parameter can be used to define the default value for the parent artifact ID. This value will be applied if a
   * Maven project does not define its parent POM in the UML model and the property #mavenProjectUseDefaultParent is set
   * to <code>true</code>.
   *
   * By default, the artifact ID of the JEAF Generator Project Parent POM is used.
   */
  @Parameter(required = false, defaultValue = "jeaf-generator-project-parent")
  private String mavenProjectDefaultParentArtifactId;

  /**
   * This parameter can be used to define the default value for the parent POM version. This value will be applied if a
   * Maven project does not define its parent POM in the UML model and the property #mavenProjectUseDefaultParent is set
   * to <code>true</code>.
   *
   * By default, version of the JEAF Generator Project Parent POM is used.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectDefaultParentVersion;

  /**
   * This parameter can be used to enforce that generated Maven projects have a parent POM, even if none is defined for
   * them in the UML model.
   *
   * If this parameter is set to `true`, the parent POM information will be taken from the configured default parent
   * settings.
   *
   * @see #mavenProjectDefaultParentGroupId
   * @see #mavenProjectDefaultParentArtifactId
   * @see #mavenProjectDefaultParentVersion
   */
  @Parameter(required = false, defaultValue = "true")
  private Boolean mavenProjectUseDefaultParent;

  /**
   * This parameter can be used to tell JEAF Generator that a project is generated from the default template model.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean mavenProjectGeneratedFromModelTemplate;

  /**
   * Parameter defines the Maven Group ID of the artifact containing the UML model.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectGenerationUMLModelArtifactGroupID;

  /**
   * Parameter defines the Maven Artifact ID of the artifact containing the UML model.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectGenerationUMLModelArtifactArtifactID;

  /**
   * Parameter defines the Maven version of the artifact containing the UML model.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectGenerationUMLModelArtifactVersion;

  /**
   * Parameter defines the path inside the UML model artifact where the XMI files are located.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectGenerationUMLModelArtifactXMIPath;

  /**
   * Parameter defines the name of the main UML file that should be used for code generation by the generated Maven
   * project.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenProjectGenerationUMLModelFile;

  /**
   * This parameter can be used to instruct JEAF Generator to add technical dependencies for the modules in addition to
   * dependencies defined in the UML model. Such technical dependencies include, for example, Reactor libraries for
   * reactive services or Spring runtime dependencies.
   *
   * By default, technical dependencies are added automatically.
   *
   * The former misspelled parameter name <code>addRequiredTechnicalDepdendencies</code> is still supported as
   * deprecated alias.
   */
  @Parameter(required = false, defaultValue = "true", alias = "addRequiredTechnicalDepdendencies")
  private Boolean addRequiredTechnicalDependencies;

  /**
   * This parameter can be used to define a pattern that is applied to determine the issue tracking URL for a domain
   * etc. if none is explicitly specified in the UML model.
   *
   * By default, no pattern is defined.
   */
  @Parameter(required = false, defaultValue = " ")
  private String issueTrackingURLPattern;

  /**
   * Parameter defines the base URL of the Maven repository where artifacts are hosted.
   */
  @Parameter(required = false, defaultValue = " ")
  private String mavenRepoBaseURL;

  /**
   * Switch can be used to generated release notes based on the information defined in the UML model.
   */
  @Parameter(required = false, defaultValue = "false")
  private Boolean generateReleaseNotes;

  /**
   * Name of the directory where release notes will be written to. The parameter is defined relative to the projects
   * base directory.
   *
   * By default, <code>releases</code> will be used.
   */
  @Parameter(required = false, defaultValue = "releases")
  private String releaseNotesDirectory;

  @Component
  private BuildPluginManager pluginManager;

  /**
   * Initialize object
   */
  public GeneratorMojo( ) {
    // Set Log4J2 configuration. Otherwise JEAF X-Fun uses its fallback configuration.
    System.setProperty("log4j2.configurationFile", "jeaf-generator-log4j2.xml");
  }

  /**
   * Execute this plugin.
   */
  @Override
  public void execute( ) throws MojoExecutionException, MojoFailureException {
    if (this.isGenerationRequested()) {
      this.checkConfiguration();
      this.resolveArtifactVersions();
      this.setDefaults();

      // Show startup info.
      this.showStartupInfo();

      // Clean *-gen directories
      this.cleanDirectories();

      // Run message constants generator
      this.runMessageConstantsGenerator();

      // Run Generator based on UML model Successful
      boolean lSuccessful = this.runUMLGenerator();

      if (lSuccessful == true) {
        // Format generated sources and resources
        if (this.codeFromUMLModelGenerated() || generateMessageConstants) {
          this.runFormatter();
        }

        // Validate OpenAPI specification
        if (generateOpenAPISpec && validateOpenAPISpec) {
          this.validateOpenAPISpec();
        }

        // Move generated Maven project files to target directory
        if (initialProjectGeneration && initialOutputDirectory != null && initialOutputDirectory.isEmpty() == false) {
          FileTools.getFileTools().tryDeleteRecursive(initialOutputDirectory, true);
          String lSourceDirectory = "./temp/" + mavenArtifactIdPattern;
          this.copyDirectory(lSourceDirectory, initialOutputDirectory);
          FileTools.getFileTools().deleteRecursive(lSourceDirectory);
        }
      }
      // Error during code generation from UML model
      else {
        if (breakBuildOnGeneratorError == true) {
          throw new MojoFailureException(
              "Problem occured during code generation from UML model. Please see log output for further details.");
        }
        else {
          this.getLog().error("");
          this.getLog().error("Error(s) during code generation. Please see log output for further details.");
          this.getLog().error(
              "For further information about how to solve them please check: https://www.jeaf-generator.io/developer-guide/error-codes");
          this.getLog().error("");
        }
      }
    }
    // Nothing should be generated.
    else {
      Log lLog = this.getLog();
      lLog.info("--------------------------------------------------------------------------------------");
      lLog.info("Starting JEAF Generator " + XFun.getVersionInfo().getVersionString() + " (www.jeaf-generator.io)");
      lLog.info("Skipping code generation. According to Maven Plugin configuration nothing should be generated.");
      lLog.info("--------------------------------------------------------------------------------------");
    }
  }

  private void checkConfiguration( ) throws MojoFailureException {
    if (initialProjectGeneration && mavenProjectUMLPackage.trim().isEmpty()) {
      throw new MojoFailureException(
          "Configuration parameter 'mavenProjectUMLPackage' is not defined even though it is required.");
    }
    if (pluginDescriptor != null) {
      this.checkPluginDependencies(pluginDescriptor.getArtifacts());
    }
    // Invalid exclude pattern is reported before generation starts, even if OpenAPI validation is disabled.
    openAPIValidationFilter = new ExcludeFileFilter(openAPIValidationExcludePattern, this.getLog());
  }

  /**
   * Old openArchitectureWare libraries contain outdated EMF, UML2 and ANTLR classes that hide the ones of JEAF
   * Generator. They are usually brought in by the dependencies of a custom template artifact.
   */
  void checkPluginDependencies( Collection<Artifact> pArtifacts ) throws MojoFailureException {
    List<String> lOAWArtifacts = findOAWArtifacts(pArtifacts);
    if (lOAWArtifacts.isEmpty() == false) {
      Log lLog = this.getLog();
      lLog.error("");
      lLog.error("JEAF Generator is no longer based on openArchitectureWare (oAW). Its old libraries must not be on the");
      lLog.error("classpath of the plugin, but the following ones were found:");
      for (String lArtifact : lOAWArtifacts) {
        lLog.error("  " + lArtifact);
      }
      lLog.error("They are usually declared as dependencies of a custom template artifact. Please remove them there");
      lLog.error("or exclude them where the template artifact is added as dependency of jeaf-generator-maven-plugin:");
      lLog.error("  <exclusions>");
      lLog.error("    <exclusion>");
      lLog.error("      <groupId>" + OAW_GROUP_ID + "</groupId>");
      lLog.error("      <artifactId>*</artifactId>");
      lLog.error("    </exclusion>");
      lLog.error("  </exclusions>");
      lLog.error("");
      throw new MojoFailureException(
          "Libraries of openArchitectureWare (" + OAW_GROUP_ID + ") found on classpath of JEAF Generator.");
    }
  }

  static List<String> findOAWArtifacts( Collection<Artifact> pArtifacts ) {
    List<String> lOAWArtifacts = new ArrayList<>();
    if (pArtifacts != null) {
      for (Artifact lArtifact : pArtifacts) {
        if (OAW_GROUP_ID.equals(lArtifact.getGroupId())) {
          String lEntry = lArtifact.getId();
          List<String> lTrail = lArtifact.getDependencyTrail();
          if (lTrail != null && lTrail.size() > 2) {
            lEntry = lEntry + " (via " + lTrail.get(1) + ")";
          }
          lOAWArtifacts.add(lEntry);
        }
      }
    }
    return lOAWArtifacts;
  }

  private void resolveArtifactVersions( ) {
    // Resolve versions of all dependencies (direct and transitive ones)
    List<Artifact> lArtifacts = new ArrayList<>(mavenProject.getArtifacts());
    Artifact lParentArtifact = mavenProject.getParentArtifact();
    if (lParentArtifact != null) {
      lArtifacts.add(lParentArtifact);
    }
    lArtifacts.add(mavenProject.getArtifact());
    Collections.sort(lArtifacts);

    // Add versions of all artifacts to dependency cache, so that they can be used during code generation.
    for (Artifact lDependency : lArtifacts) {
      String lProjectID = lDependency.getGroupId() + ":" + lDependency.getArtifactId();
      String lVersion = lDependency.getVersion();
      this.getLog().debug(lProjectID + ":" + lVersion);
      ArtifactCache.addArtifactVersion(lProjectID, lVersion);
    }
  }

  private void setDefaults( ) {
    if (sourceTestDirectory == null) {
      sourceTestDirectory = sourceDirectory;
    }
    if (sourceTestGenDirectory == null) {
      sourceTestGenDirectory = sourceGenDirectory;
    }
    if (resourceTestDirectory == null) {
      resourceTestDirectory = resourceDirectory;
    }
    if (resourceTestGenDirectory == null) {
      resourceTestGenDirectory = resourceGenDirectory;
    }

    // Cleanup custom check files
    List<String> lCleanedCustomCheckFiles = new ArrayList<>();
    for (String lNext : customCheckFiles) {
      if (lNext.trim().isEmpty() == false) {
        lCleanedCustomCheckFiles.add(lNext.trim());
      }
    }
    customCheckFiles = lCleanedCustomCheckFiles;

    if (generateReleaseNotes && mavenProject.isExecutionRoot() && mavenProject.getPackaging().equals("pom")) {
      generateReleaseNotes = true;
    }
    else {
      generateReleaseNotes = false;
    }

    // Resolve default parent POM if it is not set
    if (mavenProjectDefaultParentVersion.trim().isEmpty()) {
      String lParentVersion = ArtifactCache
          .getArtifactVersion(mavenProjectDefaultParentGroupId + ":" + mavenProjectDefaultParentArtifactId);
      if (lParentVersion != null) {
        mavenProjectDefaultParentVersion = lParentVersion;
      }
      else {
        mavenProjectDefaultParentVersion = "UNKNOWN";
      }
    }

    if (generateGeneratorProjectParentPOM && initialProjectGeneration
        && mavenProjectGeneratedFromModelTemplate == false) {
      mavenProjectGenerationUMLModelFile = umlModelFile;
    }
  }

  private String getPackageWhitelist( ) {
    return packages.stream().collect(Collectors.joining("; "));
  }

  private String getCustomCheckFiles( ) {
    return customCheckFiles.stream().collect(Collectors.joining("; "));
  }

  private void showStartupInfo( ) {
    Log lLog = this.getLog();
    lLog.info("--------------------------------------------------------------------------------------");
    lLog.info("Starting JEAF Generator " + XFun.getVersionInfo().getVersionString() + " (www.jeaf-generator.io)");
    lLog.info("--------------------------------------------------------------------------------------");
    if (this.isUMLGenerationRequested() == true) {
      lLog.info("UML Model File:                                   " + umlModelFile);
      lLog.info("UML Profile File:                                 " + jmmProfileFile);
      if (customProfileFile != null && customProfileFile.trim().isEmpty() == false) {
        lLog.info("Custom UML Profile File                           " + customProfileFile);
      }
      if (xmiDirectory != null) {
        lLog.info("XMI Path:                                         " + xmiDirectory);
      }
      if (modelArtifactGroupID != null) {
        lLog.info("Model Artifact Group-ID:                          " + modelArtifactGroupID);
      }
      if (modelArtifactArtifactID != null) {
        lLog.info("Model Artifact-ID:                                " + modelArtifactArtifactID);
      }
      if (modelArtifactXMIPath != null) {
        lLog.info("Model Artifact XMI Path:                          " + modelArtifactXMIPath);
      }
      lLog.info(" ");
    }

    if (generateMavenProjectStructure == false && generateGeneratorProjectParentPOM == false) {
      if (this.codeFromUMLModelGenerated()) {
        lLog.info("sourceDirectory (slot 'src'):                     " + sourceDirectory);
        lLog.info("sourceGenDirectory (slot 'src_gen'):              " + sourceGenDirectory);
        lLog.info("resourceDirectory (slot 'res'):                   " + resourceDirectory);
        lLog.info("resourceGenDirectory(slot 'res_gen'):             " + resourceGenDirectory);
        lLog.info("sourceTestDirectory (slot 'src_test'):            " + sourceTestDirectory);
        lLog.info("sourceTestGenDirectory (slot 'src_test_gen'):     " + sourceTestGenDirectory);
        lLog.info("resourceTestDirectory (slot 'res_test'):          " + resourceTestDirectory);
        lLog.info("resourceTestGenDirectory (slot 'res-test-gen'):   " + resourceTestGenDirectory);
      }

      if (breakBuildOnGeneratorError == false) {
        lLog.warn("");
        lLog.warn(
            "Errors during code generation do not break the build. Please make sure that this is configured intentionally.");
        lLog.warn("");
      }

      lLog.info(" ");
      lLog.info("UML Modeling Tool:                                " + umlModelingTool.getDisplayName());
      if (this.codeFromUMLModelGenerated()) {
        lLog.info("Target Runtime:                                   " + targetRuntime.name());
        if (targetRuntime != TargetRuntime.SPRING) {
          lLog.info("Enterprise Java Type:                             " + enterpriseJavaType.name());
        }
      }

      if (restLibrary != null && this.generateREST()) {
        lLog.info("REST Library:                                     " + restLibrary.name());
      }

      lLog.info(" ");
      lLog.info("Packages:                                         " + this.getPackageWhitelist());
      String lIgnoredResources = Tools.getCollectionTools().toString(ignoredResourceFiles, ", ");
      if (lIgnoredResources.trim().isEmpty()) {
        lIgnoredResources = "none";
      }
      lLog.info("Ignored resource files:                           " + lIgnoredResources);
      lLog.info("Line ending:                                      " + lineEnding);

      if (useMultiModuleWorkflow) {
        lLog.info("Using multi-module workflow:                      " + useMultiModuleWorkflow);
        lLog.info("Running all checks:                               " + this.runAllChecks());
        lLog.info(" ");
      }

      if (profileGeneration) {
        lLog.info("Profile generation:                               " + profileGeneration);
        lLog.info(" ");
      }

      if (generateCustomConstraints) {
        lLog.info("Generate Custmom Constraints:                     " + generateCustomConstraints);
      }
      if (generateServiceObjects) {
        lLog.info("Generate Service Objects:                         " + generateServiceObjects);
        lLog.info("Make ServiceObjects immutable:                    " + generateImmutableClasses);

        if (generateHeavyExtensibleEnums) {
          lLog.info("Generate heavy style extensible enums:            " + generateHeavyExtensibleEnums);
        }
        if (generateDeprecatedGetterForBooleans) {
          lLog.info("Deprecated getters for boolean properties:        " + generateDeprecatedGetterForBooleans);
        }
        lLog.info("Generate Constants for Attribute Names:           " + generateConstantsForAttributeNames);
        lLog.info("Generate of(...):                                 " + generateOfOperation);
        lLog.info("Generate of(...) for OpenAPI Data Types:          " + generateOfOperationForOpenAPIDataType);
        lLog.info("Generate valueOf(...) for OpenAPI Data Types:     " + generateValueOfForOpenAPIDataTypes);
      }
      if (generateExceptionClasses) {
        lLog.info("Generate Exception Classes:                       " + generateExceptionClasses);
      }
      if (generateServiceInterfaces || generateReactiveServiceInterfaces) {
        lLog.info("Generate Service Interfaces:                      " + generateServiceInterfaces);
        lLog.info("Generate Reactive Service Interfaces:             " + generateReactiveServiceInterfaces);
        lLog.info(" ");
      }
      if (generateServiceProxies) {
        lLog.info("Generate Service Proxies:                         " + generateServiceProxies);
        lLog.info(" ");
      }
      if (generateServiceProviderInterfaces) {
        lLog.info("Generate Service Provider Interfaces:             " + generateServiceProviderInterfaces);
        lLog.info(" ");
      }
      if (generateServiceProviderImpls) {
        lLog.info("Generate Service Provider Impls:                  " + generateServiceProviderImpls);
        lLog.info(" ");
      }
      if (this.generateREST()) {
        lLog.info("Generate REST Resources:                          " + generateRESTResources);
        lLog.info("Generate Reactive REST Resources:                 " + generateReactiveRESTResources);
        lLog.info(" ");
        lLog.info("Generate REST Security Annotation:                " + generateSecurityAnnotation);
        if (defaultSecurityRoleName.length() > 0) {
          lLog.info("Default Security Role Name:                       " + defaultSecurityRoleName);
        }
        if (useDeprecatedSpringSecuredAnnotation) {
          lLog.info("Use deprecated Spring @Secured annotation:        " + useDeprecatedSpringSecuredAnnotation);
        }
        lLog.info("Generate REST Request Validation:                 " + generateRESTRequestValidation);
        lLog.info("Generate REST Response Validation:                " + generateRESTResponseValidation);
        if (filterCustomHeaders == false) {
          lLog.info("Filter custom headers:                            " + filterCustomHeaders);
        }
        if (restPathPrefix.length() > 0) {
          lLog.info("REST Path Prefix:                                 " + restPathPrefix);
        }
      }

      if (generateRESTServiceProxies || generateReactiveRESTServiceProxies) {
        lLog.info("Generate REST Service Proxies:                    " + generateRESTServiceProxies);
        lLog.info("Generate Reactive REST Service Proxies:           " + generateReactiveRESTServiceProxies);
        lLog.info(" ");
      }

      if (generateRESTServiceProxyConfigFile) {
        lLog.info("Generate REST Service Default Config File:        " + generateRESTServiceProxyConfigFile);
      }
      if (generateActivityInterfaces) {
        lLog.info("Generate Activity Interfaces:                     " + generateActivityInterfaces);
      }
      if (generateActivityImpls) {
        lLog.info("Generate Activity Impls:                          " + generateActivityImpls);
      }
      if (generatePOJOs) {
        lLog.info("Generate POJO's:                                  " + generatePOJOs);
        lLog.info("Make POJO's serializable:                         " + makePOJOsSerializable);
        lLog.info("Make POJO's immutable:                            " + generateImmutableClasses);

        if (generateHeavyExtensibleEnums) {
          lLog.info("Generate heavy style extensible enums:            " + generateHeavyExtensibleEnums);
        }
        lLog.info("Generate Constants for Attribute Names:           " + generateConstantsForAttributeNames);
        lLog.info("Generate of(...):                                 " + generateOfOperation);
        lLog.info("Generate valueOf(...) for OpenAPI Data Types:     " + generateValueOfForOpenAPIDataTypes);
      }

      if (this.generatePlainJava()) {
        if (allowTypeWildcardsForGenerics) {
          lLog.info("Allow type wildcards for generics:                " + allowTypeWildcardsForGenerics);
        }

        if (generateEqualsAndHashCode) {
          lLog.info("Generate equals() and hashCode():                 " + generateEqualsAndHashCode);
        }
        if (generateEqualsAndHashCodeForStandardClasses) {
          lLog.info("Generate equals() and hashCode() for 'normal'     ");
          lLog.info("classes:                                          " + generateEqualsAndHashCodeForStandardClasses);
        }
        if (generateEqualsAndHashCodeForCompositeDataTypes) {
          lLog.info("Generate equals() and hashCode() for composite");
          lLog.info(
              "data types:                                       " + generateEqualsAndHashCodeForCompositeDataTypes);
        }
        if (generateEqualsAndHashCodeForOpenAPIDataTypes) {
          lLog.info("Generate equals() and hashCode() for OpenAPI");
          lLog.info(
              "data types:                                       " + generateEqualsAndHashCodeForOpenAPIDataTypes);
        }
        if (implementComparableForOpenAPIDataTypes) {
          lLog.info("Implement Compareable for OpenAPIDataTypes:       " + implementComparableForOpenAPIDataTypes);
        }

        if (neverInlineOpenAPIDataTypes) {
          lLog.info("Never inline OpneAPIDataTypes in OpenAPI spec:    " + neverInlineOpenAPIDataTypes);
        }

        if (generateNotNullAnnotationForSingleValuedProperties) {
          lLog.info("Generate NotNull annotation for                   ");
          lLog.info(
              "single valued properties:                         "
                  + generateNotNullAnnotationForSingleValuedProperties);
          lLog.info(
              "NotNull annotation name:                          " + notNullAnnotationNameForSingleValuedProperties);
        }

        if (generateNotEmptyAnnotationForMultiValuedProperties) {
          lLog.info("Generate NotEmpty annotation for                   ");
          lLog.info(
              "multi valued properties:                          "
                  + generateNotEmptyAnnotationForMultiValuedProperties);
          lLog.info(
              "NotEmpty annotation name:                         " + notEmptyAnnotationNameForMultiValuedProperties);
        }
        lLog.info("Enum subset annotation class name:                " + enumSubsetAnnotationClassName);
        lLog.info("Type restriction annotation class name:           " + typeRestrictionAnnotationClassName);
      }

      if (this.generateServices()) {
        if (generateNotNullAnnotationForSingleValuedServiceParameters) {
          lLog.info("Generate NotNull annotation for                   ");
          lLog.info("single valued service parameters:                 "
              + generateNotNullAnnotationForSingleValuedServiceParameters);
          lLog.info(
              "NotNull annotation name:                          "
                  + notNullAnnotationNameForSingleValuedServiceParameters);
        }

        if (generateNotEmptyAnnotationForMultiValuedServiceParameters) {
          lLog.info("Generate NotEmpty annotation for                   ");
          lLog.info("multi valued service parameters:                  "
              + generateNotEmptyAnnotationForMultiValuedServiceParameters);
          lLog.info(
              "NotEmpty annotation name:                         "
                  + notEmptyAnnotationNameForMultiValuedServiceParameters);
        }
      }

      if (this.generateREST()) {
        if (generateNotNullAnnotationForSingleValuedRESTParameters) {
          lLog.info("Generate NotNull annotation for                   ");
          lLog.info(
              "single valued REST parameters:                    "
                  + generateNotNullAnnotationForSingleValuedRESTParameters);
          lLog.info(
              "NotNull annotation name:                          "
                  + notNullAnnotationNameForSingleValuedRESTParameters);
        }

        if (generateNotEmptyAnnotationForMultiValuedRESTParameters) {
          lLog.info("Generate NotEmpty annotation for                   ");
          lLog.info("multi valued REST parameters:                     "
              + generateNotEmptyAnnotationForMultiValuedRESTParameters);
          lLog.info(
              "NotEmpty annotation name:                         "
                  + notEmptyAnnotationNameForMultiValuedRESTParameters);
        }
      }

      if (generateDomainObjects) {
        lLog.info("Generate Domain Objects:                          " + generateDomainObjects);
        lLog.info("Generate Constants for Attribute Names:           " + generateConstantsForAttributeNames);
      }
      if (generateObjectMappers) {
        lLog.info("Generate Object Mappers:                          " + generateObjectMappers);
      }
      if (generateComponentImpls) {
        lLog.info("Generate Component Impls:                         " + generateComponentImpls);
      }
      if (generateComponentRuntimeClasses) {
        lLog.info("Generate Component Runtime Classe:                " + generateComponentRuntimeClasses);
      }
      if (generateGlobalParts) {
        lLog.info("Generate Global Parts:                            " + generateGlobalParts);
      }
      if (generateJUnitTests) {
        lLog.info("Generate JUnit Test Cases:                        " + generateJUnitTests);
      }

      if (generateTypesReport) {
        lLog.info(" ");
        lLog.info("Generate Types Report                             " + generateTypesReport);
        lLog.info("Types Report Name                                 " + typesReportName);
        lLog.info("Types Report File Name                            " + typesReportFileName
            + deprecationReportFormat.getExtension());
        lLog.info("Types Report Stereotypes                          " + typesReportStereotypes);
        lLog.info("Types Report Show Alias                           " + typesReportShowAlias);
        lLog.info("Types Report Alias Row Name                       " + typesReportAliasRowName);
        lLog.info("Types Report Show Package                         " + typesReportShowPackage);
        lLog.info("Types Report Show Properties                      " + typesReportShowProperties);
        lLog.info("Types Report Group by Package                     " + typesReportGroupByPackage);
        lLog.info(" ");
      }

      if (generateModelReport) {
        lLog.info("Generate Model Report                             " + generateModelReport);
      }

      if (nextMajorReleasePublishingDate.isEmpty() == false) {
        lLog.info("Next major release publishing date                " + nextMajorReleasePublishingDate);
        if (nextMajorReleaseVersion.isEmpty() == false) {
          lLog.info("Next major release version                        " + nextMajorReleaseVersion);
        }
        lLog.info(" ");
      }

      if (generateBreakingChangesReport) {
        lLog.info("Generate Breaking Changes Report                  " + generateBreakingChangesReport);
        lLog.info("Breaking Changes Report Name                      " + breakingChangesReportName);
        lLog.info("Breaking Changes Report File Name                 " + breakingChangesReportFileName
            + deprecationReportFormat.getExtension());
        lLog.info("Breaking Changes Group by Package                 " + breakingChangesReportGroupByPackage);
        lLog.info(" ");
      }

      if (generateMigrationReport) {
        lLog.info("Generate Migration Report                         " + generateMigrationReport);
        lLog.info("Migration Report File Name                        " + migrationReportFileName);
        lLog.info(" ");
      }

      if (generateRESTDeprecationReport) {
        lLog.info("Generate REST Deprecation Report                  " + generateRESTDeprecationReport);
        lLog.info("REST Deprecation Report Name                      " + restDeprecationReportName);
        lLog.info("REST Deprecation Report File Name                 " + restDeprecationReportFileName
            + deprecationReportFormat.getExtension());
        lLog.info("REST Deprecation Report Format                    " + deprecationReportFormat);
        lLog.info(" ");
      }

      if (generateJavaDeprecationReport) {
        lLog.info("Generate Java Deprecation Report                  " + generateJavaDeprecationReport);
        lLog.info("Java Deprecation Report Name                      " + javaDeprecationReportName);
        lLog.info("Java Deprecation Report File Name                 " + javaDeprecationReportFileName
            + deprecationReportFormat.getExtension());
        lLog.info("Java Deprecation Report Format                    " + deprecationReportFormat);
        lLog.info(" ");
      }

      if (generateToDoReport) {
        lLog.info("Generate ToDo Report                              " + generateToDoReport);
        lLog.info("ToDo Report Name                                  " + toDoReportName);
        lLog.info("ToDo Report group by package                      " + groupToDoReportByPackage);
        lLog.info("ToDo Report File Name                             " + toDoReportFileName
            + toDoReportFormat.getExtension());
        lLog.info("ToDo Report Format                                " + toDoReportFormat);
        lLog.info(" ");
      }

      if (generateSecurityRolesReport) {
        lLog.info("Generate Security Roles Report                    " + generateSecurityRolesReport);
        lLog.info("Security Roles Report Name                        " + securityRolesReportName);
        lLog.info("Security Roles Report File Name                   " + securityRolesReportFileName
            + securityRolesReportFormat.getExtension());
        lLog.info("Security Roles Report Format                      " + securityRolesReportFormat);
        lLog.info("List unsecured REST endpoints                     " + listUnsecuredRESTEndpoints);
      }

      if (generateOpenAPISpec) {
        lLog.info("Generate OpenAPI Specification:                   " + generateOpenAPISpec);
        lLog.info("Generate dependent OpenAPI Specifications:        " + generateDependentOpenAPISpecs);
        lLog.info("Use transitive OpenAPI dependencies:              " + useTransitiveOpenAPIDependencies);
        lLog.info("Active OpenAPI Validation Groups:                 " + activeOpenAPIValidationGroups);
        if (openAPISpecVersionInfo.length() > 0) {
          lLog.info("OpenAPI Spec Version Info:                        " + openAPISpecVersionInfo);
        }
        lLog.info("Validate OpenAPI Specification:                   " + validateOpenAPISpec);
        if (validateOpenAPISpec) {
          lLog.info("Validate referenced OpenAPI Specifications:       " + validateReferencedOpenAPISpecs);
          if (openAPIValidationFilter.getExcludePattern() != null) {
            lLog.info(
                "OpenAPI Validation exclude pattern:               " + openAPIValidationFilter.getExcludePattern());
          }
        }
        lLog.info("Disable OpenAPI Dependency Checks:                " + disableOpenAPIDependencyChecks);
        lLog.info("OpenAPI spec reference default location:          " + openAPISpecReferenceDefaultLocation);
        lLog.info("OpenAPI Version:                                  " + openAPIVersion.name());
        lLog.info("OpenAPI Specification file extensions:            " + openAPIExtensions.toString());
        lLog.info("Enable YAML 1.1 compatibility mode:               " + enableYAML11Compatibility);
        lLog.info("OpenAPI YAML multi-line comment style:            " + openAPICommentStyle);

        if (openAPILiteralQuotationCharacter.isEmpty() == false) {
          lLog.info("OpenAPI Enum literal quotation character:         " + openAPILiteralQuotationCharacter);
        }

        if (openAPIExampleQuotationCharacter.isEmpty() == false) {
          lLog.info("OpenAPI example value quotation character:        " + openAPIExampleQuotationCharacter);
        }

        if (openAPIContactName.isEmpty() == false) {
          lLog.info("OpenAPI Contact Name:                             " + openAPIContactName);
        }
        if (openAPIContactURL.isEmpty() == false) {
          lLog.info("OpenAPI Contact URL:                              " + openAPIContactURL);
        }
        if (openAPIContactEmail.isEmpty() == false) {
          lLog.info("OpenAPI Contact EMail:                            " + openAPIContactEmail);
        }
        if (openAPILicenseName.isEmpty() == false) {
          lLog.info("OpenAPI License Name:                             " + openAPILicenseName);
        }
        if (openAPILicenseURL.isEmpty() == false) {
          lLog.info("OpenAPI License URL:                              " + openAPILicenseURL);
        }
        if (openAPITermsOfUseURL.isEmpty() == false) {
          lLog.info("OpenAPI Terms of Use URL:                         " + openAPITermsOfUseURL);
        }
        if (openAPINamespacePackages.isEmpty() == false) {
          lLog.info("OpenAPI namespace packages:                       " + openAPINamespacePackages);
        }

        lLog.info("Add ignored header fields to OpenAPI spec:        " + addIgnoredHeadersToOpenAPISpec);
        lLog.info("Suppress not required nullable in OpenAPI spec:   " + suppressNotRequiredNullableInOpenAPISpec);
      }

      if (generateOpenAPISpec || this.generateREST()) {
        lLog.info("REST default success status code:                 " + restDefaultSuccessStatusCode);
        lLog.info("REST default success void status code:            " + restDefaultVoidStatusCode);

        if (suppressTechnicalHeaders) {
          lLog.info("Suppress technical http headers:                  " + suppressTechnicalHeaders);
        }
        lLog.info(" ");
      }

      if (generateJAXRSAnnotations && this.generateREST()) {
        lLog.info("Generate JAX-RS annotations:                      " + generateJAXRSAnnotations);
      }
      if (generateJacksonAnnotations && generatePlainJava()) {
        lLog.info("Generate Jackson annotations:                     " + generateJacksonAnnotations);
        lLog.info("Generate @JsonAutoDetect on class:                " + generateJSONAutoDetectAnnotationOnClass);
        lLog.info(
            "Generate @JsonSetter for builders:                " + generateJsonSetterAnnotationOnBuilderOperations);
        lLog.info("Enable SemVer for JSON serialization:             " + enableSemVerForJSON);
        lLog.info("Ignore unknown subtypes default value:            " + ignoreUnknownSubtypesDefault);
        lLog.info("Supported Jackson versions:                       " + this.toString(jacksonVersions));
        lLog.info("Suffix for Jackson 2 specific classes:            " + jackson2Suffix.trim());
        lLog.info("Sub package for Jackson 2 specific classes:       " + jackson2Subpackage.trim());
        lLog.info("Suffix for Jackson 3 specific classes:            " + jackson3Suffix.trim());
        lLog.info("Sub package for Jackson 3 specific classes:       " + jackson3Subpackage.trim());
      }

      if (generateJSONSerializers) {
        lLog.info("Generate JSON serializers:                        " + generateJSONSerializers);
        lLog.info(" ");
      }

      if (javaGenericSoftLinkType.isEmpty() == false && this.generatePlainJava()) {
        lLog.info("Java generic soft link type:                      " + javaGenericSoftLinkType);
      }

      if (openAPIGenericSoftLinkType.isEmpty() == false && generateOpenAPISpec) {
        lLog.info("OpenAPI generic soft link type:                   " + openAPIGenericSoftLinkType);
      }

      if (softLinkSuffix.isEmpty() == false && (this.generatePlainJava() || generateOpenAPISpec)) {
        lLog.info("Soft link suffix:                                 " + softLinkSuffix);
        lLog.info("Use soft link suffix in Java:                     " + useSoftLinkSuffixInJava);
        lLog.info("Use soft link suffix in OpenAPI:                  " + useSoftLinkSuffixInOpenAPI);
      }

      if (suppressAllWarnings) {
        lLog.info("Suppress all warnings:                            " + suppressAllWarnings);
      }

      if (suppressWarnings.isEmpty() == false) {
        lLog.info("Suppress all warnings:                            "
            + suppressWarnings.stream().collect(Collectors.joining("; ")));
      }

      if (addGeneratedAnnotation) {
        lLog.info("Generate @Generated annotation:                   " + addGeneratedAnnotation);
        lLog.info("Add generation timestamp:                         " + addGenerationTimestamp);
        lLog.info("Add generation comment:                           " + generationComment);
      }

      if (addDocumentationAnnotations) {
        lLog.info("Add documentation annotations:                    " + addDocumentationAnnotations);
        lLog.info("Alias Annotation Class:                           " + aliasAnnotationClassName);
        lLog.info("Example Annotation Class:                         " + exampleAnnotationClassName);
        lLog.info("Breaking Change Notice Annotation Class:          " + breakingChangeNoticeAnnotationClassName);
        lLog.info("Deprecation Notice Annotation Class:              " + deprecationNoticeAnnotationClassName);
        lLog.info("ToDo Annotation Class:                            " + toDoAnnotationClassName);
        lLog.info("ToDo Enumeration Type:                            " + toDoTypeClassName);
      }

      if (generateMessageConstants) {
        lLog.info("Generate Message Constants:                       " + generateMessageConstants);
      }

      if (this.generateJavaClasses()) {
        if (generateValidAnnotationForClasses) {
          lLog.info("Generate @Valid annotation  for classes:          " + generateValidAnnotationForClasses);
          lLog.warn(
              "Please remove 'generateValidAnnotationForClasses' from your configuration. This flag will not be supported in the near future as it is not really required.");
        }

        if (generateValidAnnotationForAssociations) {
          lLog.info("Generate @Valid annotation for associations:      " + generateValidAnnotationForAssociations);
        }

        if (generateValidationAnnotationsForAttributesFromMultiplicity) {
          lLog.info("Generate Validation Annotations for attributes:   "
              + generateValidationAnnotationsForAttributesFromMultiplicity);
        }

        if (generateValidationAnnotationsForDerivedProperties) {
          lLog.info("Validation Annotations for derived properties:    "
              + generateValidationAnnotationsForDerivedProperties);
        }

        if (generateValidationAnnotationsForAssociationsFromMultiplicity) {
          lLog.info("Generate Validation Annotations for associations: "
              + generateValidationAnnotationsForAssociationsFromMultiplicity);
        }
        if (generateValidationAnnotationsForOperationParametersFromMultiplicity) {
          lLog.info("Validation Annotations for operation parameters:  "
              + generateValidationAnnotationsForOperationParametersFromMultiplicity);
        }
        if (generateValidationAnnotationsForServiceOperationParametersFromMultiplicity) {
          lLog.info("Validation Annotations for service parameters:   "
              + generateValidationAnnotationsForServiceOperationParametersFromMultiplicity);
        }
        if (generateValidationAnnotationsForBuilderProperties) {
          lLog.info("Generate Validation Annotations for builder:      "
              + generateValidationAnnotationsForBuilderProperties);
        }
        if (generateObjectValidationInBuilder) {
          lLog.info("Add object validation to builders:                " + generateObjectValidationInBuilder);
        }
        if (generatePublicSettersForAssociations) {
          lLog.info("Generate public setters for associations:         " + generatePublicSettersForAssociations);
        }
        if (generateNullChecksForToOneAssociations) {
          lLog.info("NULL checks for to one associations:              " + generateNullChecksForToOneAssociations);
        }

        if (generatePublicObjectView) {
          lLog.info("Generate public view for POJO's / ServiceObjects: " + generatePublicObjectView);
        }

        if (useArraysOnlyForPrimitives) {
          lLog.info("Use arrays for primitives only:                   " + useArraysOnlyForPrimitives);
        }

        if (disableSaveCopyOfCollectionsInBuilders) {
          lLog.info("Disable save copy of collections in builders:     " + disableSaveCopyOfCollectionsInBuilders);
        }

        // Print information about immutability behavior
        if (disableImmutabilityOfCollections) {
          lLog.info("Disable immutability for collections:             " + disableImmutabilityOfCollections);
        }
        if (disableImmutabilityOfArrays) {
          lLog.info("Disable immutability for non-binary arrays:       " + disableImmutabilityOfArrays);
        }
        if (disableImmutabilityOfBinaryData) {
          lLog.info("Disable immutability for binary arrays:           " + disableImmutabilityOfBinaryData);
        }

        if (enableLegacyBuilderStyle) {
          lLog.info("Enable legacy builder style:                      " + enableLegacyBuilderStyle);
        }

        if (useGenericBuilderPattern) {
          lLog.info("Using generic builder pattern:                    " + useGenericBuilderPattern);
        }

        if (generateBuilderWithAllMandatoryFields) {
          lLog.info("Generate builder with all manadatory fields:      " + generateBuilderWithAllMandatoryFields);
        }

        if (enforceExplicitDefaultValueForOptionalPrimitives) {
          lLog.info("Enforce explicit default value for optional");
          lLog.info(
              "    primitve properties / parameters:             " + enforceExplicitDefaultValueForOptionalPrimitives);
        }

        if (enableDetailedToStringMethod) {
          lLog.info("Enable detailed toString():                       " + enableDetailedToStringMethod);
        }
      }

      if (generatePersistentObjects) {
        lLog.info("Generate Persistent Objects:                      " + generatePersistentObjects);
        lLog.info(" ");
        lLog.info("Generate Constants for Attribute Names:           " + generateConstantsForAttributeNames);
        lLog.info("OID Row Name:                                     " + peristentObjectsOIDRowName);
        lLog.info("Version Label Row Name:                           " + peristentObjectsVersionLabelRowName);
      }

      if (enforceCustomTemplateExecution) {
        lLog.info(" ");
        lLog.info("Enforce custom root template execution:           " + enforceCustomTemplateExecution);
      }

      if (customRootTemplate.equals(DEFAULT_CUSTOM_ROOT) == false) {
        lLog.info(" ");
        lLog.info("Custom Root Template:                             " + customRootTemplate);
        if (customTemplateParameters != null && customTemplateParameters.isEmpty() == false) {
          lLog.info("Custom Template Parameters:                       ");
          for (Entry<String, String> lNext : customTemplateParameters.entrySet()) {
            lLog.info(
                "                                                  \"" + lNext.getKey() + "\":\"" + lNext.getValue()
                    + "\"");
          }
        }
      }

      if (customCheckFiles.isEmpty() == false) {
        lLog.info(" ");
        lLog.info("Custom Check Files:                               " + this.getCustomCheckFiles());
        lLog.info(" ");
      }

      if (disableAllNonMandatoryChecks) {
        lLog.info(" ");
        lLog.info("Disable all non-mandatory checks:                 " + disableAllNonMandatoryChecks);
        lLog.info(" ");
      }
      if (nonMandatoryCheckExclusions.isEmpty() == false) {
        lLog.info(" ");
        lLog.info(
            "Non mandatory check exclusions:                   "
                + String.join("; ", nonMandatoryCheckExclusions.stream().map(e -> e.getModelElementName()).toList()));
        lLog.info(" ");
      }

      if (generateJavaClasses()) {
        lLog.info(" ");
        lLog.info("Javadoc Company Tag:                              " + fileHeaderCompany);
        lLog.info("Javadoc Author Tag:                               " + fileHeaderAuthor);
        lLog.info("Javadoc Copyright Tag:                            " + fileHeaderCopyright);
        lLog.info("Javadoc Version Tag:                              " + fileHeaderVersion);
        lLog.info(" ");

        lLog.info("Java formatter stylesheet:                        " + javaFormatterStyleFile);
        lLog.info("XML formatter stylesheet:                         " + xmlFormatterStyleFile);
        lLog.info(" ");
      }
    }
    else {
      lLog.info("Generate Maven Project Structure:                 " + generateMavenProjectStructure);
      lLog.info("Generate JEAF Generator Project Parent POM:       " + generateGeneratorProjectParentPOM);

      if (initialProjectGeneration) {
        lLog.info("Initial Maven Project generation:                 " + initialProjectGeneration);
        lLog.info("Output directory for initial project creation:    " + initialOutputDirectory);
      }
      lLog.info("Maven Project Name pattern:                       " + mavenProjectNamePattern);
      lLog.info("Maven Project Description pattern:                " + mavenProjectDescriptionPattern);
      lLog.info("Maven Project URL pattern:                        " + mavenProjectURLPattern);
      lLog.info("Maven Project Group-Id pattern:                   " + mavenGroupIdPattern);
      lLog.info("Maven Project Artifact-Id pattern:                " + mavenArtifactIdPattern);
      lLog.info("Maven Project SCM Path pattern:                   " + mavenScmPathPattern);
      lLog.info("Maven Project Version Property Name pattern:      " + mavenVersionPropertyNamePattern);
      lLog.info("Default version for unknown artifacts:            " + mavenArtifactDefaultVersion);
      lLog.info("Maven Project archetype:                          " + mavenProjectDefaultArchetype);
      lLog.info("Maven Project UML package:                        " + mavenProjectUMLPackage);
      lLog.info("Default UML model coordinates source:             " + defaultUMLCoordinatesSource.name());
      lLog.info("Maven Project default parent group ID:            " + mavenProjectDefaultParentGroupId);
      lLog.info("Maven Project default parent artifact ID:         " + mavenProjectDefaultParentArtifactId);
      lLog.info("Maven Project default parent version:             " + mavenProjectDefaultParentVersion);
      lLog.info("Use default parent:                               " + mavenProjectUseDefaultParent);
      lLog.info("Generated from default model template:            " + mavenProjectGeneratedFromModelTemplate);

      lLog.info("Maven Group ID of UML artifact for project:       " + mavenProjectGenerationUMLModelArtifactGroupID);
      lLog.info(
          "Maven Artifact ID of UML artifact for project:    " + mavenProjectGenerationUMLModelArtifactArtifactID);
      lLog.info("Maven version of UML artifact for project:        " + mavenProjectGenerationUMLModelArtifactVersion);
      lLog.info("XMI path within UML artifact for project:         " + mavenProjectGenerationUMLModelArtifactXMIPath);
      lLog.info("UML model file for project:                       " + mavenProjectGenerationUMLModelFile);

      lLog.info("Add required technical dependencies:              " + addRequiredTechnicalDependencies);
      lLog.info("Issue Tracking URL pattern:                       " + issueTrackingURLPattern);
      lLog.info(" ");
    }

    if (generateReleaseNotes) {
      lLog.info(" ");
      lLog.info("Generate Release Notes:                           " + generateReleaseNotes);
      lLog.info("Release Notes Directory:                          " + releaseNotesDirectory);
      if (mavenRepoBaseURL != null && !mavenRepoBaseURL.isEmpty()) {
        lLog.info("Maven Repo Base URL:                              " + mavenRepoBaseURL);
      }
      lLog.info(" ");
    }
  }

  private boolean generateJavaClasses( ) {
    return this.generatePlainJava() || generateDomainObjects || generatePersistentObjects;
  }

  private boolean generateServices( ) {
    return generateServiceInterfaces || generateReactiveServiceInterfaces;
  }

  private boolean generatePlainJava( ) {
    return generatePOJOs || generateServiceObjects;
  }

  private boolean generateREST( ) {
    return generateRESTResources || generateReactiveRESTResources;
  }

  private void cleanDirectories( ) {
    if (this.codeFromUMLModelGenerated()) {
      FileTools lFileTools = Tools.getFileTools();
      if (cleanSourceGen == true) {
        this.getLog().info("Cleaning src-gen directory '" + sourceGenDirectory + "'.");
        lFileTools.tryDeleteRecursive(sourceGenDirectory, true);
        lFileTools.createDirectory(sourceGenDirectory);
      }
      if (cleanResourceGen == true) {
        this.getLog().info("Cleaning res-gen directory '" + resourceGenDirectory + "'.");
        lFileTools.tryDeleteRecursive(resourceGenDirectory, true);
        lFileTools.createDirectory(resourceGenDirectory);
      }
      if (cleanSourceTestGen == true) {
        this.getLog().info("Cleaning src-tes-gen directory '" + sourceTestGenDirectory + "'.");
        lFileTools.tryDeleteRecursive(sourceTestGenDirectory, true);
        lFileTools.createDirectory(sourceTestGenDirectory);
      }
      if (cleanResourceTestGen == true) {
        this.getLog().info("Cleaning res-test-gen directory '" + resourceTestGenDirectory + "'.");
        lFileTools.tryDeleteRecursive(resourceTestGenDirectory, true);
        lFileTools.createDirectory(resourceTestGenDirectory);
      }
      this.getLog().info(" ");
    }
  }

  /**
   * Method runs the UML generator. The UML generator is based on Eclipse Xpand and the Modeling Workflow Engine (MWE).
   *
   * @throws MojoFailureException
   */
  private boolean runUMLGenerator( ) throws MojoFailureException {
    // Check if UML generation should be executed.
    boolean lSuccessful;
    if (this.isUMLGenerationRequested()) {
      // Prepare XMI file
      this.prepareXMIFiles();

      this.cleanSystemProperties();

      // Configure all system properties for UML Generator.
      System.setProperty("maven.version", mavenProject.getVersion());
      System.setProperty("info.version", fileHeaderVersion);
      System.setProperty("info.company", fileHeaderCompany);
      System.setProperty("info.copyright", fileHeaderCopyright);
      System.setProperty("info.author", fileHeaderAuthor);

      System.setProperty("list.custom.checkfiles", this.getCustomCheckFiles());

      System.setProperty("list.pkgs.whitelist", this.getPackageWhitelist());
      System.setProperty(PROPERTY_PREFIX + "runAllChecks", this.runAllChecks().toString());
      System.setProperty(PROPERTY_PREFIX + "skipModelChecks", this.skipModelChecks().toString());
      System.setProperty(GenerationProfiler.PROFILING_ENABLED, profileGeneration.toString());
      System.setProperty(LineEnding.PROPERTY, lineEnding.name());

      // Set exclusions
      System.setProperty(PROPERTY_PREFIX + "disableAllNonMandatoryChecks", disableAllNonMandatoryChecks.toString());
      CheckExclusionCache.setExclusions(nonMandatoryCheckExclusions);

      System.setProperty("switch.gen.custom.constraints", generateCustomConstraints.toString());
      System.setProperty("switch.gen.global.parts", generateGlobalParts.toString());
      System.setProperty("switch.gen.services", generateServiceInterfaces.toString());
      System.setProperty(PROPERTY_PREFIX + "generateReactiveServiceInterfaces",
          generateReactiveServiceInterfaces.toString());
      System.setProperty("switch.gen.service.proxies", generateServiceProxies.toString());
      System.setProperty("switch.gen.service.provider.interfaces", generateServiceProviderInterfaces.toString());
      System.setProperty("switch.gen.persistent.objects", generatePersistentObjects.toString());
      System.setProperty("switch.gen.activity.interfaces", generateActivityInterfaces.toString());
      System.setProperty("switch.gen.activity.impls", generateActivityImpls.toString());
      System.setProperty("switch.gen.object.mappers", generateObjectMappers.toString());
      System.setProperty("switch.gen.component.runtime.classes", generateComponentRuntimeClasses.toString());
      System.setProperty("switch.gen.component.impls", generateComponentImpls.toString());
      System.setProperty("switch.gen.service.provider.impls", generateServiceProviderImpls.toString());
      System.setProperty("switch.gen.rest.resources", generateRESTResources.toString());
      System.setProperty(PROPERTY_PREFIX + "generateReactiveRESTResources", generateReactiveRESTResources.toString());

      System.setProperty("switch.gen.rest.security.useDeprecatedSpringSecuredAnnotation",
          useDeprecatedSpringSecuredAnnotation.toString());
      System.setProperty("switch.gen.rest.security.annotation", generateSecurityAnnotation.toString());
      System.setProperty("switch.gen.security.default.security.role", defaultSecurityRoleName);

      System.setProperty("switch.gen.rest.validation.request", generateRESTRequestValidation.toString());
      System.setProperty("switch.gen.rest.validation.response", generateRESTResponseValidation.toString());
      System.setProperty("switch.gen.rest.filter.custom.headers", filterCustomHeaders.toString());
      System.setProperty("switch.gen.rest.path.prefix", restPathPrefix);
      System.setProperty("switch.gen.rest.service.proxy", generateRESTServiceProxies.toString());
      System.setProperty(PROPERTY_PREFIX + "generateReactiveRESTServiceProxies",
          generateReactiveRESTServiceProxies.toString());

      System.setProperty("switch.gen.rest.service.proxy.config.file", generateRESTServiceProxyConfigFile.toString());
      System.setProperty("switch.gen.service.objects", generateServiceObjects.toString());
      System.setProperty("switch.gen.exception.classes", generateExceptionClasses.toString());
      System.setProperty("switch.gen.pojos", generatePOJOs.toString());

      System.setProperty(PROPERTY_PREFIX + "allowTypeWildcardsForGenerics",
          allowTypeWildcardsForGenerics.toString());

      System.setProperty("switch.gen.equalsAndHashCode.all", generateEqualsAndHashCode.toString());
      System.setProperty("switch.gen.equalsAndHashCode.standard",
          generateEqualsAndHashCodeForStandardClasses.toString());
      System.setProperty("switch.gen.equalsAndHashCode.composite.datatype",
          generateEqualsAndHashCodeForCompositeDataTypes.toString());
      System.setProperty("switch.gen.equalsAndHashCode.openapi.datatype",
          generateEqualsAndHashCodeForOpenAPIDataTypes.toString());

      System.setProperty(PROPERTY_PREFIX + "implementCompareableForOpenAPIDataTypes",
          implementComparableForOpenAPIDataTypes.toString());

      System.setProperty(PROPERTY_PREFIX + "neverInlineOpenAPIDataTypes", neverInlineOpenAPIDataTypes.toString());

      // NotNull / NotEmpty annotations for properties / POJOs / ServiceObjects
      System.setProperty(PROPERTY_PREFIX + "generateNotNullAnnotationForSingleValuedProperties",
          generateNotNullAnnotationForSingleValuedProperties.toString());
      System.setProperty(PROPERTY_PREFIX + "notNullAnnotationNameForSingleValuedProperties",
          notNullAnnotationNameForSingleValuedProperties);
      System.setProperty(PROPERTY_PREFIX + "generateNotEmptyAnnotationForMultiValuedProperties",
          generateNotEmptyAnnotationForMultiValuedProperties.toString());
      System.setProperty(PROPERTY_PREFIX + "notEmptyAnnotationNameForMultiValuedProperties",
          notEmptyAnnotationNameForMultiValuedProperties.toString());

      // NotNull / NotEmpty annotations for services
      System.setProperty(PROPERTY_PREFIX + "generateNotNullAnnotationForSingleValuedServiceParameters",
          generateNotNullAnnotationForSingleValuedServiceParameters.toString());
      System.setProperty(PROPERTY_PREFIX + "notNullAnnotationNameForSingleValuedServiceParameters",
          notNullAnnotationNameForSingleValuedServiceParameters);
      System.setProperty(PROPERTY_PREFIX + "generateNotEmptyAnnotationForMultiValuedServiceParameters",
          generateNotEmptyAnnotationForMultiValuedServiceParameters.toString());
      System.setProperty(PROPERTY_PREFIX + "notEmptyAnnotationNameForMultiValuedServiceParameters",
          notEmptyAnnotationNameForMultiValuedServiceParameters.toString());

      // NotNull / NotEmpty annotations for REST parameters
      System.setProperty(PROPERTY_PREFIX + "generateNotNullAnnotationForSingleValuedRESTParameters",
          generateNotNullAnnotationForSingleValuedRESTParameters.toString());
      System.setProperty(PROPERTY_PREFIX + "notNullAnnotationNameForSingleValuedRESTParameters",
          notNullAnnotationNameForSingleValuedRESTParameters);
      System.setProperty(PROPERTY_PREFIX + "generateNotEmptyAnnotationForMultiValuedRESTParameters",
          generateNotEmptyAnnotationForMultiValuedRESTParameters.toString());
      System.setProperty(PROPERTY_PREFIX + "notEmptyAnnotationNameForMultiValuedRESTParameters",
          notEmptyAnnotationNameForMultiValuedRESTParameters.toString());
      System.setProperty(PROPERTY_PREFIX + "enumSubsetAnnotationClassName", enumSubsetAnnotationClassName);
      System.setProperty(PROPERTY_PREFIX + "typeRestrictionAnnotationClassName", typeRestrictionAnnotationClassName);

      System.setProperty("switch.gen.immutable.classes", generateImmutableClasses.toString());
      System.setProperty("switch.gen.serializable.pojos", makePOJOsSerializable.toString());
      System.setProperty("switch.gen.heavy.extensible.enums", generateHeavyExtensibleEnums.toString());
      System.setProperty(PROPERTY_PREFIX + "generateDeprecatedGetterForBooleans",
          generateDeprecatedGetterForBooleans.toString());
      System.setProperty("switch.gen.domain.objects", generateDomainObjects.toString());
      System.setProperty("switch.gen.junits", generateJUnitTests.toString());

      System.setProperty("switch.gen.types.report", generateTypesReport.toString());
      System.setProperty("switch.gen.types.report.name", typesReportName.toString());
      System.setProperty("switch.gen.types.report.filename", typesReportFileName.toString());
      System.setProperty("switch.gen.types.report.showAlias", typesReportShowAlias.toString());
      System.setProperty("switch.gen.types.report.aliasRowName", typesReportAliasRowName);
      System.setProperty("switch.gen.types.report.showPackage", typesReportShowPackage.toString());
      System.setProperty("switch.gen.types.report.showProperties", typesReportShowProperties.toString());
      System.setProperty("switch.gen.types.report.groupByPackage", typesReportGroupByPackage.toString());
      System.setProperty("switch.gen.types.report.stereotypes", typesReportStereotypes);

      System.setProperty(PROPERTY_PREFIX + "generateModelReport", generateModelReport.toString());

      System.setProperty(PROPERTY_PREFIX + "nextMajorReleasePublishingDate", nextMajorReleasePublishingDate);
      System.setProperty(PROPERTY_PREFIX + "nextMajorReleaseVersion", nextMajorReleaseVersion);

      System.setProperty("switch.gen.breaking.changes.report", generateBreakingChangesReport.toString());
      System.setProperty("switch.gen.breaking.changes.report.name", breakingChangesReportName.toString());
      System.setProperty("switch.gen.breaking.changes.report.filename", breakingChangesReportFileName.toString());
      System.setProperty("switch.gen.breaking.changes.report.groupByPackage",
          breakingChangesReportGroupByPackage.toString());
      System.setProperty(PROPERTY_PREFIX + "generateMigrationReport", generateMigrationReport.toString());
      System.setProperty(PROPERTY_PREFIX + "migrationReportFileName", migrationReportFileName.toString());

      System.setProperty("switch.gen.rest.deprecation.report", generateRESTDeprecationReport.toString());
      System.setProperty("switch.gen.rest.deprecation.report.name", restDeprecationReportName.toString());
      System.setProperty("switch.gen.rest.deprecation.report.filename", restDeprecationReportFileName.toString());

      System.setProperty("switch.gen.java.deprecation.report", generateJavaDeprecationReport.toString());
      System.setProperty("switch.gen.java.deprecation.report.name", javaDeprecationReportName.toString());
      System.setProperty("switch.gen.java.deprecation.report.filename", javaDeprecationReportFileName.toString());

      System.setProperty(PROPERTY_PREFIX + "generateToDoReport", generateToDoReport.toString());
      System.setProperty(PROPERTY_PREFIX + "toDoReportName", toDoReportName.toString());
      System.setProperty(PROPERTY_PREFIX + "toDoReportFileName", toDoReportFileName.toString());
      System.setProperty(PROPERTY_PREFIX + "toDoReportFormat", toDoReportFormat.toString());
      System.setProperty(PROPERTY_PREFIX + "groupToDoReportByPackage", groupToDoReportByPackage.toString());

      System.setProperty("switch.gen.deprecation.report.format", deprecationReportFormat.name());

      System.setProperty("switch.gen.security.roles.report", generateSecurityRolesReport.toString());
      System.setProperty("switch.gen.security.roles.report.name", securityRolesReportName.toString());
      System.setProperty("switch.gen.security.roles.report.filename", securityRolesReportFileName.toString());
      System.setProperty("switch.gen.security.roles.report.format", securityRolesReportFormat.name());
      System.setProperty("switch.gen.security.roles.report.list.unsecured.endpoints",
          listUnsecuredRESTEndpoints.toString());

      System.setProperty("switch.gen.openapispec", generateOpenAPISpec.toString());
      System.setProperty(PROPERTY_PREFIX + "generateDependentOpenAPISpecs", generateDependentOpenAPISpecs.toString());
      System.setProperty(PROPERTY_PREFIX + "useTransitiveOpenAPIDependencies",
          useTransitiveOpenAPIDependencies.toString());
      System.setProperty("switch.gen.openapi.checkOpenAPIDependencies",
          Boolean.toString(!disableOpenAPIDependencyChecks));
      System.setProperty("switch.gen.openapi.version", openAPIVersion.name());

      System.setProperty(PROPERTY_PREFIX + "openAPISpecVersionInfo", openAPISpecVersionInfo.toString());

      System.setProperty(PROPERTY_PREFIX + "activeOpenAPIValidationGroups", activeOpenAPIValidationGroups.toString());
      System.setProperty(PROPERTY_PREFIX + "openAPISpecReferenceDefaultLocation", openAPISpecReferenceDefaultLocation);
      System.setProperty("switch.gen.openapi.yaml.11.comapitibility", enableYAML11Compatibility.toString());
      System.setProperty("switch.gen.openapi.openAPICommentStyle", openAPICommentStyle.toString());
      System.setProperty(PROPERTY_PREFIX + "openAPILiteralQuotationCharacter", openAPILiteralQuotationCharacter);
      System.setProperty(PROPERTY_PREFIX + "openAPIExampleQuotationCharacter", openAPIExampleQuotationCharacter);

      System.setProperty("switch.gen.openapi.openAPIContactName", openAPIContactName.toString());
      System.setProperty("switch.gen.openapi.openAPIContactURL", openAPIContactURL.toString());
      System.setProperty("switch.gen.openapi.openAPIContactEmail", openAPIContactEmail.toString());
      System.setProperty("switch.gen.openapi.openAPILicenseName", openAPILicenseName.toString());
      System.setProperty("switch.gen.openapi.openAPILicenseURL", openAPILicenseURL.toString());
      System.setProperty("switch.gen.openapi.openAPITermsOfUseURL", openAPITermsOfUseURL.toString());
      System.setProperty(PROPERTY_PREFIX + "openAPINamespacePackages", openAPINamespacePackages);

      System.setProperty("switch.gen.rest.suppress.technical.headers", suppressTechnicalHeaders.toString());
      System.setProperty("switch.gen.openapi.addIgnoredHeadersToOpenAPISpec",
          addIgnoredHeadersToOpenAPISpec.toString());

      System.setProperty("switch.gen.jaxrs.annotations", generateJAXRSAnnotations.toString());
      System.setProperty("switch.gen.jackson.annotations", generateJacksonAnnotations.toString());

      System.setProperty(PROPERTY_PREFIX + "jacksonVersions", this.toString(jacksonVersions));
      System.setProperty(PROPERTY_PREFIX + "jackson2Suffix", jackson2Suffix.trim());
      System.setProperty(PROPERTY_PREFIX + "jackson2Subpackage", jackson2Subpackage.trim());
      System.setProperty(PROPERTY_PREFIX + "jackson3Suffix", jackson3Suffix.trim());
      System.setProperty(PROPERTY_PREFIX + "jackson3Subpackage", jackson3Subpackage.trim());

      System.setProperty("switch.gen.jackson.jsonautodetect.on.class",
          generateJSONAutoDetectAnnotationOnClass.toString());

      System.setProperty(PROPERTY_PREFIX + "generateJsonSetterAnnotationOnBuilderOperations",
          generateJsonSetterAnnotationOnBuilderOperations.toString());
      System.setProperty("switch.gen.enable.json.semver", enableSemVerForJSON.toString());
      System.setProperty(PROPERTY_PREFIX + "ignoreUnknownSubtypesDefault", ignoreUnknownSubtypesDefault.toString());
      System.setProperty("switch.gen.json.serializers", generateJSONSerializers.toString());
      System.setProperty("switch.gen.enable.name.constants", generateConstantsForAttributeNames.toString());
      System.setProperty("switch.gen.target.runtime", targetRuntime.name());
      System.setProperty("switch.gen.enterprise.java", enterpriseJavaType.name());
      if (restLibrary != null) {
        System.setProperty("switch.gen.target.rest.library", restLibrary.name());
      }
      if (restDefaultSuccessStatusCode.length() > 0) {
        System.setProperty("switch.gen.target.rest.success.status.code", restDefaultSuccessStatusCode.toString());
      }
      if (restDefaultVoidStatusCode.length() > 0) {
        System.setProperty("switch.gen.target.rest.void.status.code", restDefaultVoidStatusCode.toString());
      }

      System.setProperty("switch.gen.of.operation", generateOfOperation.toString());
      System.setProperty("switch.gen.of.operation.openapi.datatype", generateOfOperationForOpenAPIDataType.toString());
      System.setProperty("switch.gen.value.of.data.types", generateValueOfForOpenAPIDataTypes.toString());

      System.setProperty("switch.gen.java.generic.soft.link.type", javaGenericSoftLinkType);
      System.setProperty("switch.gen.java.generic.soft.link.type.use", useSoftLinkSuffixInJava.toString());
      System.setProperty("switch.gen.openapi.generic.soft.link.type", openAPIGenericSoftLinkType);
      System.setProperty("switch.gen.openapi.generic.soft.link.suffix", softLinkSuffix);
      System.setProperty("switch.gen.openapi.generic.soft.link.suffix.use", useSoftLinkSuffixInOpenAPI.toString());

      System.setProperty("switch.gen.suppress.warnings", suppressWarnings.stream().collect(Collectors.joining("; ")));
      System.setProperty("switch.gen.suppress.all.warnings", suppressAllWarnings.toString());
      System.setProperty("switch.gen.add.generated.annotation", addGeneratedAnnotation.toString());
      System.setProperty("switch.gen.add.generation.timestamp", addGenerationTimestamp.toString());
      System.setProperty("switch.gen.generation.comment", generationComment.toString());

      System.setProperty(PROPERTY_PREFIX + "addDocumentationAnnotations", addDocumentationAnnotations.toString());
      System.setProperty(PROPERTY_PREFIX + "aliasAnnotationClassName", aliasAnnotationClassName);
      System.setProperty(PROPERTY_PREFIX + "exampleAnnotationClassName", exampleAnnotationClassName);
      System.setProperty(PROPERTY_PREFIX + "breakingChangeNoticeAnnotationClassName",
          breakingChangeNoticeAnnotationClassName);
      System.setProperty(PROPERTY_PREFIX + "deprecationNoticeAnnotationClassName",
          deprecationNoticeAnnotationClassName);
      System.setProperty(PROPERTY_PREFIX + "toDoAnnotationClassName", toDoAnnotationClassName);
      System.setProperty(PROPERTY_PREFIX + "toDoTypeClassName", toDoTypeClassName);

      System.setProperty("switch.gen.suppress.classname.openapi", suppressClassNameCommentInOpenAPISpec.toString());

      System.setProperty(PROPERTY_PREFIX + "suppressNotRequiredNullableInOpenAPISpec",
          suppressNotRequiredNullableInOpenAPISpec.toString());

      System.setProperty("switch.gen.enable.valid.annotation.classes", generateValidAnnotationForClasses.toString());
      System.setProperty("switch.gen.enable.valid.annotation.associations",
          generateValidAnnotationForAssociations.toString());

      System.setProperty("switch.gen.enable.validation.annotation.attributes",
          generateValidationAnnotationsForAttributesFromMultiplicity.toString());

      System.setProperty(PROPERTY_PREFIX + "generateValidationAnnotationsForDerivedProperties",
          generateValidationAnnotationsForDerivedProperties.toString());

      System.setProperty(PROPERTY_PREFIX + "generateValidationAnnotationsForOperationParametersFromMultiplicity",
          generateValidationAnnotationsForOperationParametersFromMultiplicity.toString());

      System.setProperty(PROPERTY_PREFIX + "generateValidationAnnotationsForServiceOperationParametersFromMultiplicity",
          generateValidationAnnotationsForServiceOperationParametersFromMultiplicity.toString());

      System.setProperty("switch.gen.enable.validation.annotation.associations",
          generateValidationAnnotationsForAssociationsFromMultiplicity.toString());
      System.setProperty(PROPERTY_PREFIX + "generateValidationAnnotationsForBuilderProperties",
          generateValidationAnnotationsForBuilderProperties.toString());

      System.setProperty("switch.gen.enable.validation.in.builder", generateObjectValidationInBuilder.toString());

      System.setProperty("switch.gen.public.setters.for.associations", generatePublicSettersForAssociations.toString());
      System.setProperty("switch.gen.null.checks.for.to.one.associations.of.service.objects",
          generateNullChecksForToOneAssociations.toString());

      System.setProperty("switch.gen.public.object.view", generatePublicObjectView.toString());

      System.setProperty("switch.gen.arrays.for.primitives.only", useArraysOnlyForPrimitives.toString());

      System.setProperty(PROPERTY_PREFIX + "disableSaveCopyOfCollectionsInBuilders",
          disableSaveCopyOfCollectionsInBuilders.toString());
      System.setProperty("switch.gen.disable.collection.immutability", disableImmutabilityOfCollections.toString());
      System.setProperty("switch.gen.disable.array.immutability", disableImmutabilityOfArrays.toString());
      System.setProperty("switch.gen.disable.binary.data.immutability", disableImmutabilityOfBinaryData.toString());

      System.setProperty("switch.gen.enable.detailed.toString", enableDetailedToStringMethod.toString());
      System.setProperty("switch.gen.enable.legacy.builder.style", enableLegacyBuilderStyle.toString());
      System.setProperty(PROPERTY_PREFIX + "useGenericBuilderPattern", useGenericBuilderPattern.toString());

      System.setProperty("switch.gen.enable.builder.for.manadatory.fields",
          generateBuilderWithAllMandatoryFields.toString());

      System.setProperty(PROPERTY_PREFIX + "enforceExplicitDefaultValueForOptionalPrimitives",
          enforceExplicitDefaultValueForOptionalPrimitives.toString());

      System.setProperty("name.oid.row", peristentObjectsOIDRowName);
      System.setProperty("name.version.label.row", peristentObjectsVersionLabelRowName);

      // System Properties for Maven code generation
      System.setProperty(PROPERTY_PREFIX + "generateMavenProjectStructure", generateMavenProjectStructure.toString());
      System.setProperty(PROPERTY_PREFIX + "generateGeneratorProjectParentPOM",
          generateGeneratorProjectParentPOM.toString());

      System.setProperty(PROPERTY_PREFIX + "initialProjectGeneration", initialProjectGeneration.toString());
      System.setProperty(PROPERTY_PREFIX + "mavenProjectNamePattern", mavenProjectNamePattern);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectDescriptionPattern", mavenProjectDescriptionPattern);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectURLPattern", mavenProjectURLPattern);
      System.setProperty(PROPERTY_PREFIX + "mavenGroupIdPattern", mavenGroupIdPattern);
      System.setProperty(PROPERTY_PREFIX + "mavenArtifactIdPattern", mavenArtifactIdPattern);
      System.setProperty(PROPERTY_PREFIX + "mavenScmPathPattern", mavenScmPathPattern);
      System.setProperty(PROPERTY_PREFIX + "issueTrackingURLPattern", issueTrackingURLPattern);
      System.setProperty(PROPERTY_PREFIX + "mavenVersionPropertyNamePattern", mavenVersionPropertyNamePattern);
      System.setProperty(PROPERTY_PREFIX + "mavenArtifactDefaultVersion", mavenArtifactDefaultVersion);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectDefaultArchetype", mavenProjectDefaultArchetype.name());
      System.setProperty(PROPERTY_PREFIX + "mavenProjectUMLPackage", mavenProjectUMLPackage);
      System.setProperty(PROPERTY_PREFIX + "defaultUMLCoordinatesSource", defaultUMLCoordinatesSource.name());
      System.setProperty(PROPERTY_PREFIX + "mavenProjectDefaultParentGroupId", mavenProjectDefaultParentGroupId);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectDefaultParentArtifactId", mavenProjectDefaultParentArtifactId);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectDefaultParentVersion", mavenProjectDefaultParentVersion);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectUseDefaultParent", mavenProjectUseDefaultParent.toString());
      System.setProperty(PROPERTY_PREFIX + "mavenProjectGeneratedFromModelTemplate",
          mavenProjectGeneratedFromModelTemplate.toString());
      System.setProperty(PROPERTY_PREFIX + "mavenProjectGenerationUMLModelArtifactGroupID",
          mavenProjectGenerationUMLModelArtifactGroupID);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectGenerationUMLModelArtifactArtifactID",
          mavenProjectGenerationUMLModelArtifactArtifactID);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectGenerationUMLModelArtifactVersion",
          mavenProjectGenerationUMLModelArtifactVersion);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectGenerationUMLModelArtifactXMIPath",
          mavenProjectGenerationUMLModelArtifactXMIPath);
      System.setProperty(PROPERTY_PREFIX + "mavenProjectGenerationUMLModelFile", mavenProjectGenerationUMLModelFile);
      System.setProperty(PROPERTY_PREFIX + "addRequiredTechnicalDependencies",
          addRequiredTechnicalDependencies.toString());

      System.setProperty(PROPERTY_PREFIX + "mavenRepoBaseURL", mavenRepoBaseURL);
      System.setProperty(PROPERTY_PREFIX + "generateReleaseNotes", generateReleaseNotes.toString());
      System.setProperty(PROPERTY_PREFIX + "releaseNotesDirectory", releaseNotesDirectory);

      if (xmiDirectory != null) {
        System.setProperty(PROPERTY_PREFIX + "xmiDirectory",
            xmiDirectory.replace(mavenProject.getBasedir().getAbsolutePath(), "${project.basedir}"));
      }
      if (modelArtifactGroupID != null) {
        System.setProperty(PROPERTY_PREFIX + "modelArtifactGroupID", modelArtifactGroupID);
      }
      if (modelArtifactArtifactID != null) {
        System.setProperty(PROPERTY_PREFIX + "modelArtifactArtifactID", modelArtifactArtifactID);
      }
      if (modelArtifactXMIPath != null) {
        System.setProperty(PROPERTY_PREFIX + "modelArtifactXMIPath", modelArtifactXMIPath);
      }
      System.setProperty(PROPERTY_PREFIX + "umlModelFile", umlModelFile);
      System.setProperty(PROPERTY_PREFIX + "jmmProfileFile", jmmProfileFile);
      if (customProfileFile != null) {
        System.setProperty(PROPERTY_PREFIX + "customProfileFile", customProfileFile);
      }

      System.setProperty("path.res.gen", resourceGenDirectory);

      // Add parameters for custom templates also as system properties.
      if (customTemplateParameters != null) {
        for (Entry<String, String> lNext : customTemplateParameters.entrySet()) {
          if (lNext.getValue() != null) {
            if (CUSTOM_PARAMETER_ORIGINAL_VALUES.containsKey(lNext.getKey()) == false) {
              CUSTOM_PARAMETER_ORIGINAL_VALUES.put(lNext.getKey(), System.getProperty(lNext.getKey()));
            }
            System.setProperty(lNext.getKey(), lNext.getValue());
          }
        }
      }

      String lXMIDirectory = this.getXMIDirectoryLocation();

      // Check if UML model file and profile file exist
      String lModelFilePath = lXMIDirectory + "/" + umlModelFile;
      File lModelFile = new File(lModelFilePath);
      String lProfileFilePath = lXMIDirectory + "/" + jmmProfileFile;
      File lProfileFile = new File(lProfileFilePath);

      File lCustomProfileFile;
      String lCustomProfileFilePath;
      if (customProfileFile != null && customProfileFile.trim().isEmpty() == false) {
        lCustomProfileFilePath = lXMIDirectory + "/" + customProfileFile;
        lCustomProfileFile = new File(lCustomProfileFilePath);
      }
      else {
        lCustomProfileFilePath = null;
        lCustomProfileFile = null;
      }

      // File with UML model does not exist.
      if (lModelFile.exists() == false) {
        throw new MojoFailureException("UML Model file " + lModelFilePath
            + " does not exist. Please make sure that the path to the UML model file is correct.");
      }
      // File with UML profile does not exist.
      else if (lProfileFile.exists() == false) {
        throw new MojoFailureException("UML profile file " + lProfileFilePath
            + " does not exist. Please make sure that the path to the UML profile file is correct.");
      }
      // Custom profile does not exist
      if (lCustomProfileFile != null && lCustomProfileFile.exists() == false) {
        throw new MojoFailureException("Custom profile file " + lCustomProfileFilePath
            + " does not exist. Please make sure that the path to your custom UML profile file is correct.");
      }
      // Model file and profile file both exist, so we can really start the generation process.
      else {
        // Build arguments for generator
        HashMap<String, String> lParams = new HashMap<>();
        lParams.put("template.root", "Root::Root");
        lParams.put("custom.root.template", customRootTemplate);
        lParams.put("output.slot", "model");
        lParams.put("model.file", lModelFilePath);
        lParams.put("profile.name", "JMM");
        lParams.put("profile.file", lProfileFilePath);
        if (lCustomProfileFile != null) {
          lParams.put("customprofile.file", lCustomProfileFilePath);
        }
        else {
          lParams.put("customprofile.file", lProfileFilePath);
        }
        lParams.put("basedir", mavenProject.getBasedir().getAbsolutePath());
        lParams.put("path.src.gen", sourceGenDirectory);
        lParams.put("path.src", sourceDirectory);
        lParams.put("path.res.gen", resourceGenDirectory);
        lParams.put("path.res", resourceDirectory);
        lParams.put("path.src.test.gen", sourceTestGenDirectory);
        lParams.put("path.src.test", sourceTestDirectory);
        lParams.put("path.res.test.gen", resourceTestGenDirectory);
        lParams.put("path.res.test", resourceTestDirectory);

        // Execute MWE workflow. This will cause the UML generation to be executed.
        if (this.codeFromUMLModelGenerated()) {
          this.getLog().info("Starting code generation from UML model " + umlModelFile);
        }
        else {
          this.getLog().info("Starting check of UML model " + umlModelFile);
        }
        // Suppress startup banner of MWE (logged with level INFO); check results are logged as warnings / errors.
        if (System.getProperty(MWE_ENGINE_LOG_LEVEL) == null) {
          System.setProperty(MWE_ENGINE_LOG_LEVEL, "warn");
        }
        WorkflowEngine lRunner = new WorkflowEngine();

        String lWorkflowFile = this.getWorkflowFile();
        GenerationProfile lProfile = profileGeneration ? GenerationProfile.start() : null;
        OpenAPIHelper.clearUnresolvedReferences();
        try {
          lSuccessful = lRunner.run(lWorkflowFile, null, lParams, null);
        }
        finally {
          this.unloadModels(lRunner.getContext());
        }
        // Unresolved references would be written into the OpenAPI specifications as invalid YAML. Logged in the same
        // format as check messages (9217).
        List<String> lUnresolvedReferences = OpenAPIHelper.getUnresolvedReferences();
        if (lUnresolvedReferences.isEmpty() == false) {
          for (String lNextProblem : lUnresolvedReferences) {
            this.getLog().error(" !!!  " + lNextProblem);
          }
          lSuccessful = false;
        }
        if (lProfile != null) {
          lProfile.report(this.getLog(),
              new File(mavenProject.getBuild().getDirectory(), "jeaf-generator-profile.csv"));
        }
      }
    }
    else {
      lSuccessful = true;
    }
    return lSuccessful;
  }

  /**
   * Unloads all models of the workflow and the cached UML profiles. Loaded models are referenced by the global UML2
   * cache adapter, so they would remain in memory for all further modules of a Maven build otherwise.
   */
  private void unloadModels(WorkflowContext pContext) {
    if (pContext != null) {
      Set<ResourceSet> lResourceSets = new HashSet<>();
      for (String lSlot : pContext.getSlotNames()) {
        Object lValue = pContext.get(lSlot);
        Collection<?> lValues = lValue instanceof Collection ? (Collection<?>) lValue : Collections.singleton(lValue);
        for (Object lNext : lValues) {
          if (lNext instanceof EObject) {
            Resource lResource = ((EObject) lNext).eResource();
            if (lResource != null && lResource.getResourceSet() != null) {
              lResourceSets.add(lResource.getResourceSet());
            }
          }
        }
      }
      for (ResourceSet lResourceSet : lResourceSets) {
        for (Resource lResource : lResourceSet.getResources()) {
          lResource.unload();
        }
        lResourceSet.getResources().clear();
      }
    }
    UML2Util2.clearProfileCache();
  }

  private Boolean skipModelChecks( ) {
    boolean lSkipModelChecks;
    if (useMultiModuleWorkflow) {
      if (this.isTopLevelModule()) {
        lSkipModelChecks = false;
      }
      else {
        lSkipModelChecks = true;
      }
    }
    else {
      lSkipModelChecks = false;
    }
    return lSkipModelChecks;
  }

  private Boolean runAllChecks( ) {
    boolean lRunAllChecks;
    if (useMultiModuleWorkflow) {
      if (this.isTopLevelModule()) {
        lRunAllChecks = true;
      }
      else {
        lRunAllChecks = false;
      }
    }
    else {
      lRunAllChecks = false;
    }
    return lRunAllChecks;
  }

  private String getWorkflowFile( ) {
    String lWorkflowFile;
    if (useMultiModuleWorkflow) {
      if (this.isTopLevelModule()) {
        lWorkflowFile = "multi-module-parent-workflow.mwe";
      }
      else {
        lWorkflowFile = "multi-module-workflow.mwe";
      }
    }
    else {
      lWorkflowFile = "default-workflow.mwe";
    }
    return lWorkflowFile;
  }

  private boolean isTopLevelModule( ) {
    boolean lTopLevelModule;
    if (mavenProject.getModules().size() > 0) {
      lTopLevelModule = true;
    }
    else {
      lTopLevelModule = false;
    }
    return lTopLevelModule;
  }

  private void preCheckXMIFiles(List<String> pUMLFiles) throws MojoFailureException {
    for (String lNextFile : pUMLFiles) {
      try {
        String lStartOfFile = FileTools.getFileTools().readLinesAsString(lNextFile, 0, 5);
        if (lStartOfFile.contains("file:/")) {
          this.getLog().warn("Warning: [9102] " + ErrorCodes.LOCAL_FILE_PATH_IN_XMI.toString(new String[] { lNextFile }));
        }
      }
      catch (IOException e) {
        this.getLog().error(e.getMessage());
      }
    }
  }

  private void prepareXMIFiles( ) throws MojoFailureException {
    Stopwatch lStopwatch = Tools.getPerformanceTools().createStopwatch("XMI file preparation", TimePrecision.MILLIS);
    lStopwatch.start();

    // Copy XMI files to working directory.
    String lXMIFiles = this.copyXMIFiles();

    // Resolve all UML files in XMI directory
    FileTools lFileTools = Tools.getFileTools();
    List<String> lExtensions = new ArrayList<>();
    lExtensions.add("*.uml");
    List<String> lUMLFiles = lFileTools.listFiles(lXMIFiles, lFileTools.createExtensionFilenameFilter(lExtensions));

    // Do some pre checks on XMI files to avoid trouble during code generation
    this.preCheckXMIFiles(lUMLFiles);

    // Fix all XMI files
    if (umlModelingTool != ModelingTool.MAGIC_DRAW) {
      this.getLog().info("Preparing XMI files to be processed by JEAF Generator");
      String lCurrentFile = null;
      try {
        for (String lNextFileName : lUMLFiles) {
          lCurrentFile = lNextFileName;
          Path lNextFile = Paths.get(lNextFileName);
          Stream<String> lLines = Files.lines(lNextFile);
          List<String> lReplacement =
              lLines.map(line -> line.replaceAll("xmlns:uml=\"http://www.eclipse.org/uml2/5.0.0/UML\"",
                  "xmlns:uml=\"http://www.eclipse.org/uml2/2.0.0/UML\"")).collect(Collectors.toList());
          lReplacement = lReplacement.stream()
              .map(line -> line.replaceAll("xmlns:standard=\"http://www.eclipse.org/uml2/5.0.0/UML/Profile/Standard\"",
                  "xmlns:standard=\"http://www.eclipse.org/uml2/schemas/Standard/1\""))
              .collect(Collectors.toList());
          Files.write(lNextFile, lReplacement);
          lLines.close();
        }
      }
      catch (IOException e) {
        throw new MojoFailureException("Unable to process XMI file" + lCurrentFile, e);
      }
    }
    lStopwatch.stop();
    if (umlModelingTool != ModelingTool.MAGIC_DRAW) {
      this.getLog().info("XMI file preparation took " + lStopwatch.getResult().getDuration() + "ms");
    }
  }

  /**
   * Method resolves the XMI directory from the Mojo configuration. This XMI directory can either be defined directly or
   * by naming an artifact that contains all required xmi files.
   *
   * @return
   * @throws MojoFailureException
   */
  private String getXMIDirectoryLocation( ) throws MojoFailureException {
    // XMI directory is defined directly.
    String lExtractDirectory = mavenProject.getBuild().getDirectory() + "/uml-model";
    String lXMIDirectory;
    StringTools lTools = Tools.getStringTools();
    if (lTools.isRealString(xmiDirectory)) {
      if (umlModelingTool == ModelingTool.MAGIC_DRAW) {
        lXMIDirectory = xmiDirectory;
      }
      else {
        lXMIDirectory = lExtractDirectory;
      }
    }
    // Try to find XMI files inside artifact
    else if (lTools.isRealString(modelArtifactGroupID) && lTools.isRealString(modelArtifactArtifactID)) {
      if (lTools.isRealString(modelArtifactXMIPath)) {
        lXMIDirectory = lExtractDirectory + "/" + modelArtifactXMIPath;
      }
      else {
        lXMIDirectory = lExtractDirectory;
      }
    }
    // Neither XMI directory is defined directly nor through Maven artifact.
    else {
      throw new MojoFailureException(
          "Path to UML model (XMI) is neither defined as direct directory (config parameter 'xmiDirectory') nor through a Maven artifact (config parameters 'modelArtifactXXX'.");
    }
    return lXMIDirectory;
  }

  /**
   * Method resolves the XMI directory from the Mojo configuration. This XMI directory can either be defined directly or
   * by naming an artifact that contains all required xmi files.
   *
   * @return
   * @throws MojoFailureException
   */
  private String copyXMIFiles( ) throws MojoFailureException {
    // XMI directory is defined directly.
    StringTools lTools = Tools.getStringTools();
    String lXMIDirectoryPath;

    if (lTools.isRealString(xmiDirectory)) {
      // Delete may be existing directory with XMI files.
      lXMIDirectoryPath = this.getXMIDirectoryLocation();

      // In case that UML Modeling Tool is not MagicDraw UML then XMI files need to be manipulated before they can be
      // processed. That's why we need to copy them first.
      if (umlModelingTool != ModelingTool.MAGIC_DRAW) {
        FileTools lFileTools = Tools.getFileTools();
        lFileTools.tryDeleteRecursive(lXMIDirectoryPath, true);

        File lXMIDirectory = new File(lXMIDirectoryPath);
        lFileTools.createDirectory(lXMIDirectory);

        List<String> lExtensions = new ArrayList<>();
        lExtensions.add("*.uml");
        List<String> lUMLFiles =
            lFileTools.listFiles(xmiDirectory, lFileTools.createExtensionFilenameFilter(lExtensions));

        try {
          for (String lFile : lUMLFiles) {
            File lSourceFile = new File(lFile);
            lFileTools.copyFile(lSourceFile, new File(lXMIDirectoryPath, lSourceFile.getName()));
          }
        }
        catch (IOException e) {
          throw new MojoFailureException("Unable to copy XMI files to working directory.", e);
        }
      }
    }
    // Try to find XMI files inside artifact
    else if (lTools.isRealString(modelArtifactGroupID) && lTools.isRealString(modelArtifactArtifactID)) {
      String lKey = modelArtifactGroupID + ":" + modelArtifactArtifactID;
      try {
        // Lookup Maven module that contains UML model
        Artifact lModelArtifact = mavenProject.getArtifactMap().get(lKey);
        if (lModelArtifact != null) {
          Assert.assertNotNull(lModelArtifact, "Model artifact not availble.");
          String lFilePath = lModelArtifact.getFile().getCanonicalPath();
          String lExtractDirectory = mavenProject.getBuild().getDirectory() + "/uml-model";
          this.getLog().info("Extracting UML model files from Maven Artifact " + lFilePath + " to directory "
              + lExtractDirectory + ".");
          Tools.getFileTools().extractZipFile(lFilePath, lExtractDirectory, Long.MAX_VALUE);
          if (lTools.isRealString(modelArtifactXMIPath)) {
            lXMIDirectoryPath = lExtractDirectory + "/" + modelArtifactXMIPath;
          }
          else {
            lXMIDirectoryPath = lExtractDirectory;
          }
        }
        // Lookup for Maven dependency failed.
        else {
          throw new MojoFailureException("Unable to resolve XMI files from artifact " + lKey
              + ". Maven artifact is not available. Please check configuration of JEAF Generator Plugin.");
        }
      }
      catch (IOException e) {
        throw new MojoFailureException("Unable to resolve and extract XMI files from artifact " + lKey, e);
      }
    }
    // Neither XMI directory is defined directly nor through Maven artifact.
    else {
      throw new MojoFailureException(
          "Path to UML model (XMI) is neither defined as direct directory (config parameter 'xmiDirectory') nor through a Maven artifact (config parameters 'modelArtifactXXX'.");
    }
    this.getLog().debug("XMI Working Directory: " + lXMIDirectoryPath);
    return lXMIDirectoryPath;
  }

  private boolean isUMLGenerationRequested( ) {
    boolean lUMLGenerationRequested;
    if (generateMavenProjectStructure || generateGeneratorProjectParentPOM || generateReleaseNotes) {
      lUMLGenerationRequested = mavenProject.isExecutionRoot();
    }
    else {
      lUMLGenerationRequested = this.runAllChecks() | this.codeFromUMLModelGenerated();
    }
    return lUMLGenerationRequested;
  }

  private boolean codeFromUMLModelGenerated( ) {
    return generateCustomConstraints | generateServiceInterfaces
        | generateReactiveServiceInterfaces
        | generateServiceProxies | generateServiceProviderInterfaces | generateServiceProviderImpls
        | generateRESTResources | generateReactiveRESTResources | generateRESTServiceProxies
        | generateReactiveRESTServiceProxies | generateRESTServiceProxyConfigFile | generateActivityInterfaces
        | generateActivityImpls | generateServiceObjects | generatePOJOs | generateDomainObjects | generateObjectMappers
        | generatePersistentObjects | generateComponentImpls | generateComponentRuntimeClasses | generateGlobalParts
        | generateExceptionClasses | generateJUnitTests | generateTypesReport | generateModelReport
        | generateBreakingChangesReport | generateRESTDeprecationReport | generateJavaDeprecationReport
        | generateOpenAPISpec | generateJSONSerializers | enforceCustomTemplateExecution | generateReleaseNotes;
  }

  private boolean isMessageConstantsGenerationRequested( ) {
    return generateMessageConstants;
  }

  private boolean isGenerationRequested( ) {
    return this.isUMLGenerationRequested() | this.isMessageConstantsGenerationRequested();
  }

  private void runMessageConstantsGenerator( ) throws MojoFailureException {
    if (generateMessageConstants == true) {
      // First we convert existing Excel workbooks containing messages afterwards we will generate message constants.
      this.generateMessageResourceFiles();
      this.generateMessageClasses();
    }
  }

  private void generateMessageResourceFiles( ) throws MojoFailureException {
    XFun.getTrace().info("");
    XFun.getTrace().info("Transforming Excel files with message definitions to XML representation.");

    // Determine output directory and check if it is valid.
    File lOutputDirectory = new File(resourceGenDirectory);
    if (lOutputDirectory.isDirectory() == true) {
      // Resolve all input files.
      List<String> lResourceFiles = this.resolveResourceFiles(resourceDirectory, ".xlsx", ignoredResourceFiles);

      // Generate resource files.
      if (lResourceFiles.isEmpty() == false) {
        ExcelToMessageResourceConverter lConverter = new ExcelToMessageResourceConverter();
        for (String lFileName : lResourceFiles) {
          String lBaseName = Tools.getFileTools().getBaseName(new File(lFileName));

          // In order top avoid problems during generation we have to ignore temporary Excel files that also endup
          // with *.xlsx.
          if (lBaseName.startsWith("~$") == false) {
            try {
              String lOutputFileName = resourceGenDirectory + "/" + lBaseName + ".xml";
              Trace lTrace = XFun.getTrace();
              lTrace.info("Converting Excel file " + lFileName + " to XML message resource " + lOutputFileName);
              ConversionResult lResult = lConverter.generateMessageResource(lFileName);

              // Trace result of conversion.
              VerificationResult lVerificationResult = lResult.getVerificationResult();
              String lMessage = lVerificationResult.getMessage();
              if (lVerificationResult.containsErrors()) {
                lTrace.error(lMessage);
              }
              else if (lVerificationResult.containsWarnings()) {
                lTrace.warn(lMessage);
              }
              else {
                lTrace.info(lMessage);
              }

              // Generate file name for message resource.
              if (lVerificationResult.containsErrors() == false) {
                Builder lProperties = DocumentProperties.Builder.newBuilder();
                lProperties.setDoctypePublic("MessageData");
                lProperties.setDoctypeSystem("MessageData.dtd");
                // XML serializer writes the line ending of the operating system.
                ByteArrayOutputStream lXML = new ByteArrayOutputStream();
                Tools.getXMLTools().writeDocument(lResult.getDocument(), lProperties.build(), lXML);
                String lContent = lineEnding.normalize(lXML.toString(StandardCharsets.UTF_8)).toString();
                Files.write(Paths.get(lOutputFileName), lContent.getBytes(StandardCharsets.UTF_8));
              }
              else {
                throw new MojoFailureException("Message resource file '" + lOutputFileName
                    + "' will not be written due to the errors in the source Excel file. For further details please refer to plugin output above.");
              }
            }
            catch (IOException e) {
              e.printStackTrace();
            }
            catch (RuntimeException e) {
              e.printStackTrace();
            }
          }
          // Ignore temporary Excel file.
          else {
            // Nothing to do
          }
        }
      }
      else {
        XFun.getTrace().info("Skipping transformation of Excel files as none were found.");
      }
    }
    // sourceGenDirectory is no a valid output directory.
    else {
      String lMessage = "'" + resourceGenDirectory + "' is not a valid output directory.";
      XFun.getTrace().info(lMessage);
    }
  }

  private void generateMessageClasses( ) {
    XFun.getTrace().info("");
    XFun.getTrace().info("Generating message constants classes");

    // Determine output directory and check if it is valid.
    File lOutputDirectory = new File(sourceGenDirectory);
    if (lOutputDirectory.isDirectory() == true) {
      // Resolve all input files.

      List<String> lResourceFiles = new ArrayList<>(0);
      lResourceFiles.addAll(this.resolveResourceFiles(resourceDirectory, ".xml", ignoredResourceFiles));
      lResourceFiles.addAll(this.resolveResourceFiles(resourceGenDirectory, ".xml", ignoredResourceFiles));

      // Create new instance of message constants generator.
      MessageConstantsGenerator lGenerator = new MessageConstantsGenerator();

      // Generate all classes.
      for (String lFileName : lResourceFiles) {
        try {
          // Print status message
          lFileName = new File(lFileName).getCanonicalPath();
          XFun.getTrace().info("Generating class for message resource '" + lFileName + "'.");

          // Try to generate class
          lGenerator.generateMessageClass(lFileName, lOutputDirectory.getCanonicalPath());
        }
        // Exception during generation
        catch (IOException e) {
          XFun.getTrace().info("Exception during generation.");
          e.printStackTrace(System.out);
        }
        catch (ApplicationException e) {
          XFun.getTrace().info("Exception during generation.");
          e.printStackTrace(System.out);
        }
        finally {
          // Insert new line.
          XFun.getTrace().info("");
        }
      }
    }
    // sourceGenDirectory is no a valid output directory.
    else {
      String lMessage = "'" + sourceGenDirectory + "' is not a valid output directory.";
      XFun.getTrace().info(lMessage);
    }
  }

  private List<String> resolveResourceFiles(String pResourceLocationPath, String pFileExtension,
      List<String> pExclusionList) {

    // Check parameters.
    Assert.assertNotNull(pResourceLocationPath, "pResourceLocationPath");
    Assert.assertNotNull(pFileExtension, "pFileExtension");

    // Get all XML files from the directory.
    List<String> lResourceFiles;
    File lMessageResourceLocation = new File(pResourceLocationPath);
    if (lMessageResourceLocation.exists() == true) {
      if (lMessageResourceLocation.isDirectory() == true) {
        // Create FileFilter and determine resource files that should be used.
        List<String> lExtensions = new ArrayList<String>();
        lExtensions.add(pFileExtension);
        FilenameFilter lFileFilter = Tools.getFileTools().createExtensionFilenameFilter(lExtensions, pExclusionList);
        File[] lFiles = lMessageResourceLocation.listFiles(lFileFilter);

        if (lFiles != null) {
          lResourceFiles = new ArrayList<String>(lFiles.length);

          // Add absolute location of files to Collection with resource files.
          for (int i = 0; i < lFiles.length; i++) {
            lResourceFiles.add(lFiles[i].getAbsolutePath());
          }
        }
        else {
          lResourceFiles = Collections.emptyList();
        }
      }
      // Only single resource file was provided.
      else {
        lResourceFiles = new ArrayList<String>(1);
        lResourceFiles.add(pResourceLocationPath);
      }
    }
    // Resource directory does not exist. This might happen e.g. in case of Git where empty directories are not checked
    // in.
    else {
      lResourceFiles = Collections.emptyList();
    }
    return lResourceFiles;
  }

  /**
   * Method takes care that the generated source code will be formatted according to the configuration of this plugin.
   *
   * @throws MojoExecutionException
   */
  private void runFormatter( ) throws MojoExecutionException {
    if (disableFormatting == true || disableSourceFormatting == true && disableResourceFormatting == true) {
      this.getLog().info(
          "Skipping formatting of generated sources and resources as it is disabled in the plugin configuration.");
    }
    else {
      this.executeImportBeautifier();
      this.executeFormatterPlugin();
    }
  }

  /**
   * Organizes the imports of all generated Java files (and of the source directory unless disabled) in parallel.
   *
   * @throws MojoExecutionException
   */
  private void executeImportBeautifier( ) throws MojoExecutionException {
    if (disableFormatting == true || disableSourceFormatting == true) {
      this.getLog().info("Skipping beautification of imports as it is disbale in the plugin configuration.");
    }
    else {
      this.getLog().info("Beautifying imports.");

      try {
        String[] lExtensions = { "java" };
        Collection<File> lFiles = FileUtils.listFiles(new File(sourceGenDirectory), lExtensions, true);
        if (disableSrcDirFormatting == false) {
          File lSourceDirectory = new File(sourceDirectory);
          if (lSourceDirectory.exists()) {
            lFiles.addAll(FileUtils.listFiles(lSourceDirectory, lExtensions, true));
          }
        }

        // Source and generated source directory may be the same.
        Map<String, File> lUniqueFiles = new LinkedHashMap<>();
        for (File lFile : lFiles) {
          lUniqueFiles.putIfAbsent(lFile.getCanonicalPath(), lFile);
        }
        this.beautifyImports(lUniqueFiles.values(), Arrays.asList(importGroups.split(",")));
      }
      catch (FileNotFoundException e) {
        throw new MojoExecutionException("FileNotFound creating beautifier output: " + sourceGenDirectory, e);
      }
      catch (IOException e) {
        throw new MojoExecutionException("Error creating beautifier output: " + sourceGenDirectory, e);
      }
    }
  }

  /**
   * @param pFiles Each file must only be contained once.
   */
  private void beautifyImports(Collection<File> pFiles, List<String> pImportGroups)
    throws IOException, MojoExecutionException {
    int lThreads = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), pFiles.size()));
    ExecutorService lExecutor = Executors.newFixedThreadPool(lThreads);
    try {
      List<Future<Void>> lResults = new ArrayList<>(pFiles.size());
      for (File lFile : pFiles) {
        lResults.add(lExecutor.submit(( ) -> {
          this.beautifyImports(lFile, pImportGroups);
          return null;
        }));
      }
      for (Future<Void> lResult : lResults) {
        try {
          lResult.get();
        }
        catch (ExecutionException e) {
          if (e.getCause() instanceof IOException) {
            throw (IOException) e.getCause();
          }
          throw new MojoExecutionException("Unexpected error while beautifying imports.", e.getCause());
        }
      }
    }
    catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new MojoExecutionException("Interrupted while beautifying imports.", e);
    }
    finally {
      lExecutor.shutdownNow();
    }
  }

  /**
   * Uses its own {@link ImportProcessor}, as it's called in parallel.
   */
  private void beautifyImports(File pFile, List<String> pImportGroups) throws IOException {
    try {
      this.getLog().debug("Beautifying imports on " + pFile.getPath());
      ImportProcessor lProcessor = new ImportProcessor();
      lProcessor.setRemoveUnusedImports(removeUnusedImports);
      Charset lUTF8 = StandardCharsets.UTF_8;
      String lOutput = lProcessor.organizeImports(FileUtils.readFileToString(pFile, lUTF8), pImportGroups);
      FileUtils.writeStringToFile(pFile, lOutput, lUTF8);
    }
    catch (com.github.javaparser.ParseException e) {
      // Don't allow a single file error to kill the whole process.
      this.getLog().error("Beautifier error on " + pFile.getCanonicalPath() + ": " + e.getMessage());
    }
  }

  /**
   * Method runs the code formatter plugin
   *
   * @throws MojoExecutionException
   */
  private void executeFormatterPlugin( ) throws MojoExecutionException {
    if (disableFormatting == true || disableSourceFormatting == true) {
      this.getLog().info("Skipping formatting of generated source files as it is disbale in the plugin configuration.");
    }
    else {
      this.getLog().info("Formatting generated code.");

      List<Dependency> lDependencies = MojoExecutor.dependencies(MojoExecutor.dependency("com.anaptecs.jeaf.generator",
          "jeaf-generator-code-styles", XFun.getVersionInfo().getVersionString()));
      Plugin lFormatterPlugin = plugin("net.revelc.code.formatter", "formatter-maven-plugin", "2.29.0", lDependencies);
      List<String> lDirectories = this.getFormatterDirectories();
      List<Element> lConfiguration = new ArrayList<>();
      lConfiguration.add(element("configFile", javaFormatterStyleFile));
      lConfiguration.add(element("configXmlFile", xmlFormatterStyleFile));
      lConfiguration.add(this.createDirectoriesElement(lDirectories));

      // The plugin formats all files sequentially. Java files are therefore formatted in parallel with the Java
      // formatter of the plugin, unless the plugin is configured by properties.
      if (this.isFormatterConfiguredByProperties() == false) {
        this.formatJavaFiles(lFormatterPlugin, lDirectories);
        lConfiguration.add(element("excludes", element("exclude", JAVA_FILES)));
      }

      // Execute Maven plugin to format all other files.
      String lFormatterGoal = goal("format");
      Xpp3Dom lFormatterConfiguration = configuration(lConfiguration.toArray(new Element[] {}));
      ExecutionEnvironment lExecutionEnvironment = executionEnvironment(mavenProject, mavenSession, pluginManager);
      executeMojo(lFormatterPlugin, lFormatterGoal, lFormatterConfiguration, lExecutionEnvironment);
    }
  }

  /**
   * Method copies all declared dependent openAPI specs to res-gen directory.
   *
   * @throws MojoExecutionException
   */
  private void copyOpenAPISpecDependencies( ) throws MojoExecutionException {
    this.getLog().info("Copying dependent OpenAPI specs.");
    if (openAPISpecDependencies.isEmpty() == false) {
      Plugin lDependencyPlugin = plugin("org.apache.maven.plugins", "maven-dependency-plugin", "3.11.0");
      String lUnpackGoal = goal("unpack");

      // Create elements for spec dependencies.
      List<Element> lElements = new ArrayList<>();
      for (Dependency lNext : openAPISpecDependencies) {
        lElements.add(element("artifactItem", element("groupId", lNext.getGroupId()),
            element("artifactId", lNext.getArtifactId()), element("outputDirectory", resourceGenDirectory)));
      }
      Element[] lDependencyElements = lElements.toArray(new Element[] {});

      StringJoiner lJoiner = new StringJoiner(",");
      for (String lExtension : openAPIExtensions) {
        StringBuilder lBuilder = new StringBuilder();
        lBuilder.append("**/");
        if (lExtension.startsWith("*") == false) {
          lBuilder.append("*");
        }
        lBuilder.append(lExtension);
        lJoiner.add(lBuilder.toString());
      }
      String lIncludes = lJoiner.toString();

      Xpp3Dom lConfiguration =
          configuration(element("artifactItems", lDependencyElements), element("includes", lIncludes));

      ExecutionEnvironment lExecutionEnvironment = executionEnvironment(mavenProject, mavenSession, pluginManager);
      executeMojo(lDependencyPlugin, lUnpackGoal, lConfiguration, lExecutionEnvironment);
    }
    else {
      this.getLog().info("No dependent OpenAPI specs defined.");
    }
  }

  /**
   * Method returns the directories that should be formatted depending on the configured formatter settings.
   *
   * @return {@link List} Directories that should be formatted. The method never returns null.
   */
  private List<String> getFormatterDirectories( ) {
    List<String> lDirectories;
    if (disableSourceFormatting == false && disableResourceFormatting == false) {
      if (disableSrcDirFormatting == false) {
        lDirectories = this.removeDuplicateDirectories(
            sourceDirectory,
            sourceGenDirectory,
            resourceGenDirectory,
            sourceTestDirectory,
            sourceTestGenDirectory,
            resourceTestGenDirectory);
      }
      else {
        lDirectories = this.removeDuplicateDirectories(
            sourceGenDirectory,
            resourceGenDirectory,
            sourceTestGenDirectory,
            resourceTestGenDirectory);
      }
    }
    else if (disableSourceFormatting == true) {
      lDirectories = this.removeDuplicateDirectories(
          resourceGenDirectory,
          resourceTestGenDirectory);
    }
    else if (disableResourceFormatting == true) {
      if (disableSrcDirFormatting == false) {
        lDirectories = this.removeDuplicateDirectories(
            sourceDirectory,
            sourceGenDirectory,
            sourceTestDirectory,
            sourceTestGenDirectory);
      }
      else {
        lDirectories = this.removeDuplicateDirectories(
            sourceGenDirectory,
            sourceTestGenDirectory);
      }
    }
    else {
      lDirectories = Collections.emptyList();
      Assert.internalError("Method must not be called if formatting is disabled completely.");
    }
    return lDirectories;
  }

  /**
   * Directories are only formatted once, as test directories default to the main directories and source and generated
   * source directory may be the same. Otherwise all files of such a directory are processed several times by the
   * formatter.
   */
  private List<String> removeDuplicateDirectories(String... pDirectories) {
    Set<String> lAddedDirectories = new HashSet<>();
    List<String> lDirectories = new ArrayList<>();
    for (String lDirectory : pDirectories) {
      if (lDirectory == null || lAddedDirectories.add(this.getCanonicalPath(lDirectory))) {
        lDirectories.add(lDirectory);
      }
    }
    return lDirectories;
  }

  private Element createDirectoriesElement(List<String> pDirectories) {
    List<Element> lElements = new ArrayList<>();
    for (String lDirectory : pDirectories) {
      lElements.add(element("directory", lDirectory));
    }
    return element("directories", lElements.toArray(new Element[] {}));
  }

  /**
   * The formatter-maven-plugin can also be configured by properties (e.g. <code>formatter.java.skip</code> or
   * <code>lineending</code>). In this case Java files are formatted by the plugin itself.
   */
  private boolean isFormatterConfiguredByProperties( ) {
    List<Properties> lAllProperties = Arrays.asList(mavenSession.getUserProperties(),
        mavenSession.getSystemProperties(), mavenProject.getProperties());
    for (Properties lProperties : lAllProperties) {
      for (String lName : lProperties.stringPropertyNames()) {
        if (lName.startsWith("formatter.") || lName.equals("lineending")) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Formats all Java files in the passed directories in parallel. Files are selected and formatted the same way as by
   * the formatter-maven-plugin.
   */
  private void formatJavaFiles(Plugin pFormatterPlugin, List<String> pDirectories) throws MojoExecutionException {
    long lStart = System.currentTimeMillis();
    Collection<Path> lFiles = this.findJavaFiles(pDirectories);
    if (lFiles.isEmpty() == false) {
      JavaSourceFormatter lFormatter = new JavaSourceFormatter(this.getPluginClassLoader(pFormatterPlugin),
          javaFormatterStyleFile, mavenProject.getBasedir(), this.getSourceEncoding(), lineEnding, this.getLog());
      Map<JavaSourceFormatter.Result, Integer> lResultCounts = new EnumMap<>(JavaSourceFormatter.Result.class);
      int lThreads = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), lFiles.size()));
      ExecutorService lExecutor = Executors.newFixedThreadPool(lThreads);
      try {
        List<Future<JavaSourceFormatter.Result>> lResults = new ArrayList<>(lFiles.size());
        for (Path lFile : lFiles) {
          lResults.add(lExecutor.submit(( ) -> lFormatter.format(lFile)));
        }
        for (Future<JavaSourceFormatter.Result> lResult : lResults) {
          lResultCounts.merge(lResult.get(), 1, Integer::sum);
        }
      }
      catch (ExecutionException e) {
        throw new MojoExecutionException("Unexpected error while formatting Java files.", e.getCause());
      }
      catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new MojoExecutionException("Interrupted while formatting Java files.", e);
      }
      finally {
        lExecutor.shutdownNow();
      }
      String lMessage = String.format("Formatted %d Java files in %d ms (Changed: %d, Unchanged: %d, Failed: %d)",
          lFiles.size(), System.currentTimeMillis() - lStart,
          lResultCounts.getOrDefault(JavaSourceFormatter.Result.FORMATTED, 0),
          lResultCounts.getOrDefault(JavaSourceFormatter.Result.UNCHANGED, 0),
          lResultCounts.getOrDefault(JavaSourceFormatter.Result.FAILED, 0));
      if (lResultCounts.containsKey(JavaSourceFormatter.Result.FAILED)) {
        this.getLog().error(lMessage);
      }
      else {
        this.getLog().info(lMessage);
      }
    }
  }

  /**
   * Finds Java files with the same settings as the formatter-maven-plugin. Each file is only contained once, so that it
   * is not formatted concurrently.
   */
  private Collection<Path> findJavaFiles(List<String> pDirectories) {
    Map<String, Path> lFiles = new LinkedHashMap<>();
    for (String lDirectory : pDirectories) {
      File lBaseDirectory = lDirectory != null ? new File(lDirectory) : null;
      if (lBaseDirectory != null && lBaseDirectory.isDirectory()) {
        DirectoryScanner lScanner = new DirectoryScanner();
        lScanner.setBasedir(lBaseDirectory);
        lScanner.setIncludes(new String[] { JAVA_FILES });
        lScanner.addDefaultExcludes();
        lScanner.setCaseSensitive(false);
        lScanner.setFollowSymlinks(false);
        lScanner.scan();
        for (String lFileName : lScanner.getIncludedFiles()) {
          // The plugin only formats files with exactly this extension.
          if (lFileName.endsWith(".java")) {
            File lFile = new File(lBaseDirectory, lFileName);
            if (lFile.canWrite()) {
              lFiles.putIfAbsent(this.getCanonicalPath(lFile.getPath()), lFile.toPath());
            }
            else {
              this.getLog().warn("File " + lFile + " is read only");
            }
          }
        }
      }
    }
    return lFiles.values();
  }

  private ClassLoader getPluginClassLoader(Plugin pPlugin) throws MojoExecutionException {
    try {
      PluginDescriptor lDescriptor = pluginManager.loadPlugin(pPlugin, mavenProject.getRemotePluginRepositories(),
          mavenSession.getRepositorySession());
      return pluginManager.getPluginRealm(mavenSession, lDescriptor);
    }
    catch (Exception e) {
      throw new MojoExecutionException("Unable to load plugin " + pPlugin.getId(), e);
    }
  }

  /**
   * Same encoding as used by the formatter-maven-plugin.
   */
  private Charset getSourceEncoding( ) {
    String lEncoding = mavenSession.getUserProperties().getProperty(SOURCE_ENCODING,
        mavenProject.getProperties().getProperty(SOURCE_ENCODING));
    return lEncoding != null && lEncoding.isEmpty() == false ? Charset.forName(lEncoding) : Charset.defaultCharset();
  }

  private String getCanonicalPath(String pPath) {
    try {
      return new File(pPath).getCanonicalPath();
    }
    catch (IOException e) {
      return new File(pPath).getAbsolutePath();
    }
  }

  private void validateOpenAPISpec( ) throws MojoExecutionException {
    this.getLog().info("");
    List<String> lInvalidSpecs = new ArrayList<>();
    try {
      // Copy dependent OpenAPI specs
      this.copyOpenAPISpecDependencies();

      // Run validation. Specs are validated in parallel, results are logged in the order of the specs.
      List<String> lOpenAPISpecs = openAPIValidationFilter.filter(this.resolveOpenAPISpecs(resourceGenDirectory));
      List<OpenAPISpecValidator.Result> lValidationResults = this.validateOpenAPISpecs(lOpenAPISpecs);
      for (int i = 0; i < lOpenAPISpecs.size(); i++) {
        String lNextOpenAPISpec = lOpenAPISpecs.get(i);
        this.getLog().info("");
        this.getLog().info("Validating OpenAPI specification " + lNextOpenAPISpec);

        OpenAPISpecValidator.Result lValidationResult = lValidationResults.get(i);
        List<String> lErrorMessages = lValidationResult.errors();

        if (lErrorMessages.isEmpty() == false) {
          lInvalidSpecs.add(lNextOpenAPISpec);
        }
        else if (lValidationResult.warnings().isEmpty()) {
          this.getLog().info("No issues detected.");
        }

        // Trace warnings and error messages.
        for (String lNextMessage : lValidationResult.warnings()) {
          this.getLog().warn(lNextMessage);
        }
        for (String lNextMessage : lErrorMessages) {
          this.getLog().error(lNextMessage);
        }
      }
    }
    catch (IOException e) {
      throw new MojoExecutionException(
          "Unable to search for OpenAPI specifications in directory " + resourceGenDirectory, e);
    }

    if (lInvalidSpecs.isEmpty() == false) {
      throw new MojoExecutionException("Validation of the following OpenAPI specification(s) failed: "
          + Arrays.toString(lInvalidSpecs.toArray()) + "\nPlease check error messages above for more details.");
    }
  }

  /**
   * @return {@link List} Validation result per spec, in the order of the passed specs.
   */
  private List<OpenAPISpecValidator.Result> validateOpenAPISpecs(List<String> pFileNames)
    throws MojoExecutionException {
    int lThreads = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), pFileNames.size()));
    ExecutorService lExecutor = Executors.newFixedThreadPool(lThreads);
    try {
      List<Future<OpenAPISpecValidator.Result>> lResults = new ArrayList<>(pFileNames.size());
      for (String lFileName : pFileNames) {
        lResults.add(lExecutor.submit(( ) -> OpenAPISpecValidator.validate(lFileName, validateReferencedOpenAPISpecs)));
      }
      List<OpenAPISpecValidator.Result> lErrorMessages = new ArrayList<>(pFileNames.size());
      for (Future<OpenAPISpecValidator.Result> lResult : lResults) {
        try {
          lErrorMessages.add(lResult.get());
        }
        catch (ExecutionException e) {
          throw new MojoExecutionException("Unexpected error while validating OpenAPI specifications.", e.getCause());
        }
      }
      return lErrorMessages;
    }
    catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new MojoExecutionException("Interrupted while validating OpenAPI specifications.", e);
    }
    finally {
      lExecutor.shutdownNow();
    }
  }

  private List<String> resolveOpenAPISpecs(String pDirectory) throws IOException {
    FilenameFilter lFilter = FileTools.getFileTools().createExtensionFilenameFilter(List.of("*.yaml", "*.yml"), null);
    return this.resolveFiles(pDirectory, lFilter);
  }

  private List<String> resolveFiles(String pDirectory, FilenameFilter pFilter) throws IOException {
    List<String> lFiles = FileTools.getFileTools().listFiles(pDirectory, pFilter);
    for (File lNextFile : FileTools.getFileTools().listFiles(new File(pDirectory))) {
      if (lNextFile.isDirectory()) {
        lFiles.addAll(this.resolveFiles(lNextFile.getCanonicalPath(), pFilter));
      }
    }
    return lFiles;
  }

  /**
   * Operation cleans up system properties between multiple runs within multi-module builds. Properties are removed (not
   * set to an empty value), so that every module behaves as if it was built on its own and defaults apply.
   */
  private void cleanSystemProperties( ) {
    for (String lKey : System.getProperties().stringPropertyNames()) {
      if (lKey.startsWith(PROPERTY_PREFIX) || lKey.startsWith("switch.gen.")) {
        System.clearProperty(lKey);
      }
    }

    // Restore system properties that were overwritten by custom template parameters of the previous module.
    for (Entry<String, String> lNext : CUSTOM_PARAMETER_ORIGINAL_VALUES.entrySet()) {
      if (lNext.getValue() != null) {
        System.setProperty(lNext.getKey(), lNext.getValue());
      }
      else {
        System.clearProperty(lNext.getKey());
      }
    }
    CUSTOM_PARAMETER_ORIGINAL_VALUES.clear();
  }

  private String toString(List<? extends Enum<?>> pVersions) {
    return pVersions.stream().map(t -> t.name()).collect(Collectors.joining("; "));
  }

  private void copyDirectory(String pSourceDirectory, String pDestinationDirectory) throws MojoFailureException {
    try {
      Files.walk(Paths.get(pSourceDirectory))
          .forEach(source -> {
            Path destination = Paths.get(pDestinationDirectory, source.toString()
                .substring(pSourceDirectory.length()));
            try {
              Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            catch (IOException e) {
              e.printStackTrace();
            }
          });
    }
    catch (IOException e) {
      throw new MojoFailureException(
          "Unable to copy created Maven project files to target directory " + pDestinationDirectory, e);
    }
  }
}
