package br.com.scriptping.web;

public record BreadcrumbItem(String label, String url) {
    public BreadcrumbItem(String label) {
        this(label, null);
    }
}
