package org.javaup.controller;

import org.javaup.dto.Result;
import org.javaup.upload.BlogImageStorage;
import org.javaup.utils.UserHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * @description: 上传api
 * @author: 阿星不是程序员
 **/
@RestController
@RequestMapping("/upload")
public class UploadController {
    private final BlogImageStorage storage;
    public UploadController(BlogImageStorage storage) { this.storage = storage; }

    private long user() {
        var current = UserHolder.getUser();
        if (current == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        return current.getId();
    }

    @PostMapping("/blog")
    public Result<String> uploadImage(@RequestParam("file") MultipartFile image) {
        return Result.ok(storage.save(user(), image));
    }

    @DeleteMapping("/blog/delete")
    public Result<Void> deleteBlogImg(@RequestParam("name") String filename) {
        storage.delete(user(), filename);
        return Result.ok();
    }
}
