package com.raulshma.kairn.buildlogic

import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.bundling.Jar
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.maven
import org.gradle.kotlin.dsl.register
import org.jetbrains.dokka.gradle.DokkaExtension
import org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

class KairnPublishingPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    project.pluginManager.apply("maven-publish")
    project.pluginManager.apply("org.jetbrains.dokka")
    project.pluginManager.apply("org.jetbrains.dokka-javadoc")

    project.group = project.providers.gradleProperty("kairnGroup").getOrElse("com.raulshma.kairn")
    project.version = project.providers.gradleProperty("kairnVersion").getOrElse("0.2.0")

    val libraryName = project.name.removePrefix("kairn-")
    val githubOwner = project.providers.gradleProperty("kairnGithubOwner").getOrElse("raulshma")
    val githubRepository = project.providers.gradleProperty("kairnGithubRepository").getOrElse("Kairn")
    val repositoryUrl = "https://github.com/$githubOwner/$githubRepository"
    val packageUrl = "https://maven.pkg.github.com/$githubOwner/$githubRepository"
    val sourceUrl = "$repositoryUrl/tree/v${project.version}/${project.name}"

    project.extensions.configure<DokkaExtension> {
      moduleName.set(project.name)
      dokkaSourceSets.configureEach {
        documentedVisibilities(VisibilityModifier.Public)
        sourceLink {
          localDirectory.set(project.projectDir)
          remoteUrl(sourceUrl)
        }
      }
    }

    if (project.plugins.hasPlugin("org.jetbrains.kotlin.multiplatform")) {
      project.extensions.configure<KotlinMultiplatformExtension> {
        withSourcesJar()
      }
    }
    if (project.plugins.hasPlugin("com.android.library")) {
      project.extensions.configure<LibraryExtension> {
        publishing {
          singleVariant("release") {
            withSourcesJar()
          }
        }
      }
      project.afterEvaluate {
        val publications = project.extensions.getByType(PublishingExtension::class.java).publications
        if (publications.findByName("release") == null) {
          publications.register("release", MavenPublication::class.java) {
            from(project.components.getByName("release"))
          }
        }
      }
    }

    val javadocJar = project.tasks.register<Jar>("javadocJar") {
      dependsOn("dokkaGeneratePublicationJavadoc")
      archiveClassifier.set("javadoc")
      from(project.layout.buildDirectory.dir("dokka/javadoc"))
    }

    project.extensions.configure<PublishingExtension> {
      repositories {
        maven {
          name = "GitHubPackages"
          url = project.uri(packageUrl)
          credentials {
            username = project.providers.gradleProperty("gpr.user").orNull
              ?: project.providers.environmentVariable("GPR_USER").orNull
            password = project.providers.gradleProperty("gpr.key").orNull
              ?: project.providers.environmentVariable("GPR_TOKEN").orNull
          }
        }
      }
      publications.withType(MavenPublication::class.java).configureEach {
        artifactId = when (name) {
          "jvm" -> "$libraryName-jvm"
          "android" -> "$libraryName-android"
          else -> libraryName
        }
        if (name == "kotlinMultiplatform" || name == "release") {
          artifact(javadocJar)
        }
        pom {
          name.set(project.name)
          description.set("Kairn ${project.name.removePrefix("kairn-")} library")
          url.set(repositoryUrl)
          licenses {
            license {
              name.set("Apache License 2.0")
              url.set("https://www.apache.org/licenses/LICENSE-2.0")
              distribution.set("repo")
            }
          }
          scm {
            url.set(repositoryUrl)
            connection.set("scm:git:$repositoryUrl.git")
            developerConnection.set("scm:git:ssh://git@github.com/$githubOwner/$githubRepository.git")
          }
          developers {
            developer {
              id.set(githubOwner)
              name.set(githubOwner)
              url.set("https://github.com/$githubOwner")
            }
          }
        }
      }
    }
  }
}
