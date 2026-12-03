package vn.hamhoc.user.service;

import vn.hamhoc.user.model.resp.MeResp;

import java.util.UUID;

public interface MeService {

    MeResp getMe(UUID userId);

    void deleteMe(UUID userId);
}