require_relative '../spec_helper'
require_relative '../fixtures/classes'

platform_is_not :windows do
  describe "BasicSocket#readpartial on a stream socket that is not connected" do
    SocketSpecs.each_ip_protocol do |family|
      before :each do
        @socket = Socket.new(family, :STREAM)
      end

      after :each do
        @socket.close
      end

      it "raises Errno::ENOTCONN" do
        -> { @socket.readpartial(1) }.should.raise(Errno::ENOTCONN)
      end
    end
  end

  describe "BasicSocket#readpartial after the peer resets the connection" do
    SocketSpecs.each_ip_protocol do |family, ip_address|
      before :each do
        @client = SocketSpecs.reset_connection(ip_address)
      end

      after :each do
        @client.close
      end

      it "raises Errno::ECONNRESET" do
        -> { @client.readpartial(1) }.should.raise(Errno::ECONNRESET)
      end
    end
  end
end
