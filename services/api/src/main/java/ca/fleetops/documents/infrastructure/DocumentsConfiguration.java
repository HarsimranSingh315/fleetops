package ca.fleetops.documents.infrastructure;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** WF-03 slice B (ADR-0020): document storage and virus scanning settings. */
@Configuration
@EnableConfigurationProperties(DocumentsProperties.class)
class DocumentsConfiguration {
}
