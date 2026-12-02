package br.com.scriptping.availability;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class DashboardController {

    @GetMapping("/mapas")
    public String maps() { return "maps"; }

    @GetMapping("/")
    public String home() {
        return "redirect:/disponibilidade";
    }

    @GetMapping("/disponibilidade")
    public String availability(@RequestParam(defaultValue = "") String groupId, Model model) {
        model.addAttribute("groupTable", groupId.isBlank());
        return "availability";
    }
}
